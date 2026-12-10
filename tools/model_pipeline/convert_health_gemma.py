#!/usr/bin/env python3
"""
Pipeline de conversão do Health Gemma para o Health_APP (Android, MediaPipe LLM Inference).

Entrada: a pasta (ou ZIP) do backup de treinamento, por exemplo do Google Drive:

    Health_Gemma/
      merged_hf/   model.safetensors, config.json, tokenizer.model, tokenizer.json, ...
      adapter/     adapter_model.safetensors, adapter_config.json, ...   (LoRA)
      prompt.txt, report.json, versions.json

Saída: Health_Gemma_Mobile.zip, que o app importa em Ajustes › Modelos de IA:

    manifest.json, model.task, prompt.txt, report.json, versions.json,
    conversion_report.json, checksums.sha256

Etapas de `convert`:
  1. Lê a pasta/ZIP com proteção contra caminhos perigosos (Zip Slip) e excesso de tamanho.
  2. Detecta os pesos completos (prioridade) ou o adaptador LoRA. Os pesos completos já têm o
     LoRA incorporado: o adaptador é ignorado e NUNCA é aplicado de novo. Só sem pesos completos o
     LoRA é juntado ao modelo base (merge, sem treino).
  3. Confere a arquitetura (Gemma 3 1B/270M, texto), os nomes dos tensores e o tokenizer.
  4. Converte e quantiza com o conversor oficial do Google (litert-torch, exemplo gemma3) para
     TF Lite com quantização INT4 dinâmica (dynamic_int4_block32 por padrão).
  5. Empacota em .task com o bundler oficial do MediaPipe (tokenizer + marcadores de conversa).
  6. Valida: estrutura do .task, inferência gulosa no TF Lite quantizado (o mesmo grafo que vai para
     o celular) com prompts sintéticos no formato do app, conferência no estilo do OutputGuard e,
     se possível, comparação com o modelo original em PyTorch (transformers).
  7. Gera o pacote com manifest.json e checksums.sha256.

Não treina nada. Não precisa (nem usa) dados de saúde reais.

Uso:
    python convert_health_gemma.py inspect  /content/drive/MyDrive/Health_Gemma
    python convert_health_gemma.py convert  /content/drive/MyDrive/Health_Gemma --out /content/saida
    python convert_health_gemma.py package-task modelo.task --out saida --id meu-modelo --name "Meu modelo"
    python convert_health_gemma.py verify   saida/Health_Gemma_Mobile.zip

Veja README.md para o passo a passo no Google Colab.
"""
from __future__ import annotations

import argparse
import datetime as _dt
import difflib
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import unicodedata
import zipfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable

FORMAT_VERSION = 1
RUNTIME = "mediapipe-llm-inference"
PACKAGE_NAME = "Health_Gemma_Mobile"
MIN_APP_VERSION_CODE = 2          # primeira versão do app com o gerenciador de modelos
DEFAULT_QUANT = "dynamic_int4_block32"
QUANT_CHOICES = ["dynamic_int4_block32", "dynamic_int4_block128", "dynamic_int8", "weight_only_int8", "fp16", "none"]
DEFAULT_KV_CACHE = 1280           # entrada + saída; cabe num celular de 4 GB
DEFAULT_PREFILL = [128, 512]
GEMMA_START = "<bos>"
GEMMA_STOPS = ["<eos>", "<end_of_turn>"]
GEMMA_PREFIX = "<start_of_turn>user\n"
GEMMA_SUFFIX = "<end_of_turn>\n<start_of_turn>model\n"

# Limites de leitura de ZIPs de entrada (o backup tem ~2 GB)
MAX_INPUT_ENTRIES = 200
MAX_INPUT_BYTES = 12 << 30
MAX_INPUT_RATIO = 200

# Mesmas regras do app (app/src/main/java/.../models/PackageExtractor.kt)
APP_TEXT_FILES = {"manifest.json", "prompt.txt", "report.json", "versions.json", "checksums.sha256",
                  "conversion_report.json", "README.md"}
SAFE_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9._ -]{0,127}")


class PipelineError(Exception):
    """Erro com mensagem para o usuário."""


def log(msg: str) -> None:
    print(f"[health-gemma] {msg}", flush=True)


# ----------------------------------------------------------------------------------------------
# Entrada: pasta ou ZIP
# ----------------------------------------------------------------------------------------------

def safe_member_parts(name: str) -> list[str]:
    """Normaliza um caminho de ZIP e recusa os perigosos (absolutos, '..', letra de unidade)."""
    n = name.replace("\\", "/")
    if not n or n.startswith("/") or re.match(r"^[A-Za-z]:", n) or any(ord(c) < 0x20 for c in n):
        raise PipelineError(f"caminho inseguro no ZIP: {name!r}")
    parts = [p for p in n.split("/") if p not in ("", ".")]
    if not parts or ".." in parts:
        raise PipelineError(f"caminho inseguro no ZIP: {name!r}")
    return parts


def safe_extract(zip_path: Path, dest: Path) -> Path:
    """Extrai um ZIP de entrada com proteção contra Zip Slip e bombas de descompactação."""
    dest = dest.resolve()
    dest.mkdir(parents=True, exist_ok=True)
    total = 0
    with zipfile.ZipFile(zip_path) as z:
        infos = z.infolist()
        if len(infos) > MAX_INPUT_ENTRIES:
            raise PipelineError("ZIP com arquivos demais")
        for info in infos:
            parts = safe_member_parts(info.filename)
            if parts[0] == "__MACOSX" or info.is_dir():
                continue
            if info.file_size > MAX_INPUT_BYTES or (info.compress_size and info.file_size / max(info.compress_size, 1) > MAX_INPUT_RATIO
                                                    and info.file_size > (64 << 20)):
                raise PipelineError(f"entrada suspeita (tamanho/compressão): {info.filename}")
            total += info.file_size
            if total > MAX_INPUT_BYTES:
                raise PipelineError("ZIP grande demais")
            target = dest.joinpath(*parts).resolve()
            if dest not in target.parents:
                raise PipelineError(f"caminho fora da pasta de destino: {info.filename}")
            target.parent.mkdir(parents=True, exist_ok=True)
            written = 0
            with z.open(info) as src, open(target, "wb") as out:
                while True:
                    chunk = src.read(1 << 20)
                    if not chunk:
                        break
                    written += len(chunk)
                    if written > info.file_size:
                        raise PipelineError(f"entrada maior que o declarado: {info.filename}")
                    out.write(chunk)
    return dest


def read_safetensors_keys(path: Path) -> dict:
    """Lê só o cabeçalho JSON de um .safetensors (sem carregar os pesos)."""
    with open(path, "rb") as f:
        raw = f.read(8)
        if len(raw) != 8:
            raise PipelineError(f"{path.name}: arquivo curto demais")
        (n,) = struct.unpack("<Q", raw)
        if n <= 0 or n > (100 << 20):
            raise PipelineError(f"{path.name}: cabeçalho safetensors inválido")
        header = json.loads(f.read(n))
    header.pop("__metadata__", None)
    return header


@dataclass
class Source:
    root: Path
    full_dir: Path | None = None
    adapter_dir: Path | None = None
    prompt: Path | None = None
    report: Path | None = None
    versions: Path | None = None
    notes: list[str] = field(default_factory=list)

    @property
    def kind(self) -> str:
        if self.full_dir:
            return "full"
        if self.adapter_dir:
            return "lora"
        return "none"


def _weight_files(d: Path) -> list[Path]:
    return sorted(p for p in d.glob("*.safetensors") if not p.name.startswith("adapter_model"))


def _find_dirs(root: Path, max_depth: int = 3) -> Iterable[Path]:
    yield root
    stack = [(root, 0)]
    while stack:
        d, depth = stack.pop()
        if depth >= max_depth:
            continue
        for c in sorted(d.iterdir()):
            if c.is_dir() and not c.name.startswith((".", "__MACOSX")):
                yield c
                stack.append((c, depth + 1))


def _find_file(root: Path, name: str) -> Path | None:
    for d in _find_dirs(root, 1):
        p = d / name
        if p.is_file():
            return p
    return None


def detect(root: Path) -> Source:
    """Acha os pesos completos (prioridade) e/ou o adaptador LoRA e os arquivos de apoio."""
    src = Source(root=root)
    fulls, adapters = [], []
    for d in _find_dirs(root):
        if (d / "config.json").is_file() and _weight_files(d):
            fulls.append(d)
        if (d / "adapter_config.json").is_file() and any(d.glob("adapter_model.*")):
            adapters.append(d)
    # Prefere a pasta chamada merged_hf; senão, a mais rasa
    fulls.sort(key=lambda p: (p.name != "merged_hf", len(p.parts)))
    adapters.sort(key=lambda p: (p.name != "adapter", len(p.parts)))
    src.full_dir = fulls[0] if fulls else None
    src.adapter_dir = adapters[0] if adapters else None
    src.prompt = _find_file(root, "prompt.txt")
    src.report = _find_file(root, "report.json")
    src.versions = _find_file(root, "versions.json")
    if src.full_dir and src.adapter_dir:
        src.notes.append("pesos completos encontrados: o adaptador LoRA será ignorado (já está incorporado)")
    return src


GEMMA3_VARIANTS = {
    # (hidden_size, num_hidden_layers) -> tamanho aceito pelo conversor oficial
    (1152, 26): "1b",
    (640, 18): "270m",
}


def check_full_weights(d: Path) -> dict:
    """Confere config.json, nomes dos tensores e tokenizer dos pesos completos."""
    cfg = json.loads((d / "config.json").read_text())
    text_cfg = cfg.get("text_config", cfg)
    model_type = text_cfg.get("model_type") or cfg.get("model_type")
    if model_type not in ("gemma3_text", "gemma3"):
        raise PipelineError(f"arquitetura {model_type!r} não suportada por este pipeline (esperado gemma3_text)")
    size = GEMMA3_VARIANTS.get((text_cfg.get("hidden_size"), text_cfg.get("num_hidden_layers")))
    if size is None:
        raise PipelineError(f"Gemma 3 com hidden_size={text_cfg.get('hidden_size')} e "
                            f"{text_cfg.get('num_hidden_layers')} camadas: o conversor oficial só aceita 1B e 270M")
    keys: set[str] = set()
    for f in _weight_files(d):
        keys |= set(read_safetensors_keys(f).keys())
    if any("lora_" in k for k in keys):
        raise PipelineError("os pesos completos ainda têm tensores LoRA separados (lora_A/lora_B): faça o merge_and_unload antes")
    needed = ["model.embed_tokens.weight", "model.norm.weight", "model.layers.0.self_attn.q_proj.weight",
              "model.layers.0.self_attn.q_norm.weight", "model.layers.0.mlp.gate_proj.weight"]
    prefix = None
    if not all(k in keys for k in needed):
        for p in ("language_model.", "model.language_model."):
            alt = [k.replace("model.", p, 1) if p == "model.language_model." else p + k for k in needed]
            if all(k in keys for k in alt):
                prefix = p
                break
        if prefix is None:
            missing = [k for k in needed if k not in keys]
            raise PipelineError(f"nomes de tensores inesperados (faltam {missing[:3]})")
    for t in ("tokenizer.model",):
        if not (d / t).is_file():
            raise PipelineError(f"{t} ausente em {d}: o MediaPipe precisa do tokenizer SentencePiece")
    return {"model_type": model_type, "size": size, "num_layers": text_cfg.get("num_hidden_layers"),
            "hidden_size": text_cfg.get("hidden_size"), "vocab_size": text_cfg.get("vocab_size"),
            "tensor_prefix": prefix, "num_tensors": len(keys), "dtype": text_cfg.get("torch_dtype") or cfg.get("torch_dtype")}


def remap_prefix(d: Path, prefix: str, out: Path) -> Path:
    """Gera uma cópia com os nomes 'model.*' esperados pelo conversor (pesos salvos de um modelo multimodal)."""
    from safetensors.torch import load_file, save_file  # noqa: import pesado só quando preciso
    out.mkdir(parents=True, exist_ok=True)
    for f in _weight_files(d):
        tensors = load_file(str(f))
        fixed = {}
        for k, v in tensors.items():
            if prefix == "model.language_model." and k.startswith(prefix):
                fixed["model." + k[len(prefix):]] = v
            elif prefix == "language_model." and k.startswith(prefix):
                fixed[k[len(prefix):]] = v
            elif "vision" not in k and "multi_modal" not in k:
                fixed[k] = v
        save_file(fixed, str(out / f.name))
    for f in d.iterdir():
        if f.is_file() and not f.name.endswith(".safetensors"):
            shutil.copy2(f, out / f.name)
    return out


def merge_adapter(adapter_dir: Path, base_model: str | None, out: Path) -> Path:
    """Junta o LoRA ao modelo base (sem treino). Só usado quando não há pesos completos."""
    import torch
    from peft import PeftModel
    from transformers import AutoModelForCausalLM, AutoTokenizer

    cfg = json.loads((adapter_dir / "adapter_config.json").read_text())
    base = base_model or cfg.get("base_model_name_or_path")
    if not base:
        raise PipelineError("adapter_config.json não informa o modelo base: use --base-model")
    log(f"juntando o LoRA ao modelo base {base} (o modelo base é baixado do Hugging Face; aceite a licença do Gemma e use HF_TOKEN)")
    model = AutoModelForCausalLM.from_pretrained(base, torch_dtype=torch.float32)
    model = PeftModel.from_pretrained(model, str(adapter_dir)).merge_and_unload()
    out.mkdir(parents=True, exist_ok=True)
    model.save_pretrained(str(out), safe_serialization=True)
    tok_src = adapter_dir if (adapter_dir / "tokenizer.model").is_file() else base
    AutoTokenizer.from_pretrained(str(tok_src)).save_pretrained(str(out))
    if not (out / "tokenizer.model").is_file() and (adapter_dir / "tokenizer.model").is_file():
        shutil.copy2(adapter_dir / "tokenizer.model", out / "tokenizer.model")
    return out


def check_tokenizer(d: Path) -> dict:
    """O .task usa tokenizer.model (SentencePiece); o treino usou tokenizer.json. Precisam concordar."""
    import sentencepiece as spm

    sp = spm.SentencePieceProcessor(model_file=str(d / "tokenizer.model"))
    info = {"sentencepiece_vocab": sp.get_piece_size()}
    for t in ["<bos>", "<eos>", "<start_of_turn>", "<end_of_turn>"]:
        tid = sp.piece_to_id(t)
        if tid == sp.unk_id():
            raise PipelineError(f"tokenizer.model não tem o marcador {t}")
        info[t] = tid
    added = d / "added_tokens.json"
    if added.is_file():
        extra = {k: v for k, v in json.loads(added.read_text()).items() if v >= sp.get_piece_size() and k != "<image_soft_token>"}
        if extra:
            raise PipelineError(f"tokens adicionados no treino que o tokenizer.model não conhece: {list(extra)[:5]}")
    try:
        from transformers import AutoTokenizer
        hf = AutoTokenizer.from_pretrained(str(d))
        samples = ["Média de 10.394 passos por dia nos últimos 7 dias.", "Você dormiu 7h 05min; SpO₂ de 97% às 23:40.",
                   "<start_of_turn>user\nOlá<end_of_turn>\n<start_of_turn>model\n"]
        mism = [s for s in samples if hf.encode(s, add_special_tokens=False) != sp.encode(s)]
        info["hf_tokenizer_matches"] = not mism
        if mism:
            log(f"AVISO: tokenizer.json e tokenizer.model diferem em {len(mism)} exemplo(s); o celular usa tokenizer.model")
    except Exception as e:  # transformers ausente não impede a conversão
        info["hf_tokenizer_matches"] = None
        log(f"comparação com tokenizer.json pulada ({e.__class__.__name__})")
    return info


# ----------------------------------------------------------------------------------------------
# Regras do app portadas para Python (mesmo comportamento do Insights.kt)
# ----------------------------------------------------------------------------------------------

MANDATORY_RULES = [
    "- Use apenas os fatos abaixo. Não invente números, datas nem informações.",
    "- Não faça diagnóstico, não cite doenças, não diga se um valor é normal, bom ou ruim e não recomende remédios ou tratamentos.",
]
FORBIDDEN = ["diagnost", "doenca", "apneia", "insonia", "arritmi", "taquicardi", "bradicardi", "hipox",
             "hipertens", "diabet", "depress", "remedio", "medicament", "tratament", "normal", "saudave",
             "preocupa", "perigo", "grave", "urgen", "emergenc", "voce tem ", "voce sofre"]
NUMBER = re.compile(r"\d+(?:[.,]\d+)*")
FACTS_PLACEHOLDER = re.compile(r"\{\{?\s*(fatos|facts)\s*\}\}?")
GUARD_MAX_LENGTH = 900


def strip_accents(s: str) -> str:
    return "".join(c for c in unicodedata.normalize("NFD", s.lower()) if unicodedata.category(c) != "Mn")


def normalize_number(raw: str) -> str:
    if re.fullmatch(r"\d{1,3}(\.\d{3})+", raw):
        raw = raw.replace(".", "")
    return ",".join((p.lstrip("0") or "0") for p in re.split(r"[.,]", raw))


def numbers_in(text: str) -> set[str]:
    return {normalize_number(m.group()) for m in NUMBER.finditer(text)}


def guard_clean(raw: str) -> str:
    s = re.sub(r"<[^>]*>", "", raw)
    s = re.sub(r"[*#_`]", "", s)
    s = re.sub(r"^\s*resumo:\s*", "", s, flags=re.IGNORECASE)
    return re.sub(r"\s+", " ", s).strip()


def output_guard(raw: str, facts: list[str], extra_allowed: str = "") -> tuple[bool, str]:
    text = guard_clean(raw)
    if not text:
        return False, "o modelo não gerou texto"
    if len(text) > GUARD_MAX_LENGTH:
        return False, "o texto passou do tamanho máximo"
    plain = strip_accents(text)
    for w in FORBIDDEN:
        if w in plain:
            return False, f"termo proibido ({w.strip()})"
    allowed = set().union(*(numbers_in(f) for f in facts)) | numbers_in(extra_allowed)
    unknown = numbers_in(text) - allowed
    if unknown:
        return False, f"números fora dos fatos ({', '.join(sorted(unknown)[:3])})"
    return True, "ok"


def app_summary_prompt(facts: list[str]) -> str:
    lines = ["Você escreve resumos curtos para um app de acompanhamento de saúde.", "Regras:", MANDATORY_RULES[0],
             "- Copie os números exatamente como estão escritos nos fatos.", MANDATORY_RULES[1],
             "- Quando faltar dado, diga só que não há registro.",
             "- Escreva em português do Brasil, falando com a pessoa (\"você\"), em tom neutro e gentil.",
             "- No máximo 4 frases, em um único parágrafo, sem listas e sem títulos.", "", "Fatos:"]
    lines += [f"- {f}" for f in facts]
    return "\n".join(lines) + "\n\nResumo:"


def template_usable(t: str | None) -> bool:
    return t is not None and len(t) <= 4000 and FACTS_PLACEHOLDER.search(t) is not None


def render_summary_prompt(template: str | None, facts: list[str]) -> str:
    """Igual ao PromptTemplate.summary do app."""
    if not template_usable(template):
        return app_summary_prompt(facts)
    body = FACTS_PLACEHOLDER.sub(lambda _: "\n".join(f"- {f}" for f in facts), template.strip())
    norm = lambda s: re.sub(r"\s+", " ", strip_accents(s)).strip()  # noqa: E731
    missing = [r for r in MANDATORY_RULES if norm(r) not in norm(body)]
    return body if not missing else "Regras obrigatórias:\n" + "\n".join(missing) + "\n\n" + body


# Casos sintéticos no formato dos fatos do app (nenhum dado real)
SYNTHETIC_CASES: list[list[str]] = [
    ["Média de 8.412 passos por dia nos últimos 7 dias (7 de 7 dias com registro).",
     "Dia com mais passos na semana: sáb, 06/12, com 12.035 passos.",
     "6 noites com registro de sono nos últimos 7 dias; duração média da sessão de 7h 05min.",
     "Frequência cardíaca de hoje: média de 72 bpm, mínima de 58 bpm e máxima de 121 bpm, em 340 medições.",
     "SpO₂: última medição de 97% em ter, 09/12; menor valor dos últimos 7 dias 95%, em 12 medições."],
    ["Média de 3.120 passos por dia nos últimos 7 dias (4 de 7 dias com registro).",
     "35% abaixo da média dos 23 dias anteriores com registro (4.800 passos por dia).",
     "Sem registros de sono nos últimos 7 dias.",
     "Sem permissão para ler frequência cardíaca.",
     "Sem registros de SpO₂ nos últimos 7 dias."],
    ["Média de 11.980 passos por dia nos últimos 7 dias (7 de 7 dias com registro).",
     "Semelhante à média dos 23 dias anteriores com registro (11.500 passos por dia).",
     "Nos últimos 30 dias, domingo foi o dia mais movimentado (média de 14.210 passos).",
     "7 noites com registro de sono nos últimos 7 dias; duração média da sessão de 6h 20min, com sono efetivo médio de 5h 55min.",
     "Horário médio de dormir 00:40 e de acordar 07:00; o horário de dormir variou cerca de 50 minutos."],
    ["Sem registros de passos nos últimos 7 dias.",
     "3 noites com registro de sono nos últimos 7 dias; duração média da sessão de 8h 10min.",
     "Noite mais curta: qua, 03/12, 7h 30min. Mais longa: sex, 05/12, 8h 50min.",
     "Frequência cardíaca de hoje: média de 66 bpm, mínima de 51 bpm e máxima de 98 bpm, em 120 medições.",
     "SpO₂: última medição de 98% em seg, 08/12; menor valor dos últimos 7 dias 96%, em 5 medições."],
    ["Média de 6.050 passos por dia nos últimos 7 dias (5 de 7 dias com registro).",
     "12% acima da média dos 20 dias anteriores com registro (5.400 passos por dia).",
     "Dia com mais passos na semana: qui, 04/12, com 9.870 passos.",
     "Não foi possível ler sono agora.",
     "Frequência cardíaca de hoje: média de 79 bpm, mínima de 62 bpm e máxima de 134 bpm, em 410 medições."],
]


# ----------------------------------------------------------------------------------------------
# Conversão
# ----------------------------------------------------------------------------------------------

def run(cmd: list[str], **kw) -> None:
    log("$ " + " ".join(cmd))
    r = subprocess.run(cmd, **kw)
    if r.returncode != 0:
        raise PipelineError(f"comando falhou ({r.returncode}): {cmd[0]} {' '.join(cmd[1:3])} …")


def convert_to_tflite(ckpt: Path, size: str, out: Path, quantize: str, prefill: list[int], kv_cache: int, python: str) -> Path:
    """Conversor oficial: litert_torch.generative.examples.gemma3.convert_gemma3_to_tflite."""
    out.mkdir(parents=True, exist_ok=True)
    before = set(out.glob("*.tflite"))
    cmd = [python, "-m", "litert_torch.generative.examples.gemma3.convert_gemma3_to_tflite",
           f"--checkpoint_path={ckpt}", f"--output_path={out}", "--output_name_prefix=health_gemma",
           f"--model_size={size}", f"--quantize={quantize}", f"--kv_cache_max_len={kv_cache}", "--mask_as_input=True"]
    cmd += [f"--prefill_seq_lens={p}" for p in prefill]
    t0 = time.time()
    run(cmd)
    produced = sorted(set(out.glob("*.tflite")) - before, key=lambda p: p.stat().st_mtime)
    if not produced:
        raise PipelineError("o conversor terminou sem gerar .tflite")
    log(f"TF Lite gerado em {time.time() - t0:.0f} s: {produced[-1].name} ({produced[-1].stat().st_size / 2**20:.0f} MiB)")
    return produced[-1]


BUNDLE_CODE = r"""
import json, sys
from mediapipe.tasks.python.genai import bundler
a = json.loads(sys.argv[1])
bundler.create_bundle(bundler.BundleConfig(
    tflite_model=a["tflite"], tokenizer_model=a["tokenizer"], start_token=a["start"], stop_tokens=a["stops"],
    output_filename=a["out"], prompt_prefix=a["prefix"], prompt_suffix=a["suffix"]))
"""


def bundle_task(tflite: Path, tokenizer: Path, out: Path, python: str) -> Path:
    """Bundler oficial do MediaPipe (mediapipe.tasks.python.genai.bundler)."""
    args = {"tflite": str(tflite), "tokenizer": str(tokenizer), "start": GEMMA_START, "stops": GEMMA_STOPS,
            "out": str(out), "prefix": GEMMA_PREFIX, "suffix": GEMMA_SUFFIX}
    run([python, "-c", BUNDLE_CODE, json.dumps(args)])
    if not out.is_file():
        raise PipelineError("o bundler terminou sem gerar o .task")
    return out


def task_entries(task: Path) -> list[str]:
    """Entradas do .task (é um ZIP; o zipfile do Python aceita os bytes de alinhamento no início)."""
    with zipfile.ZipFile(task) as z:
        return z.namelist()


def check_task_structure(task: Path) -> list[str]:
    """Mesma checagem do app (TaskFormat.isMediaPipeTask) + listagem do ZIP."""
    with open(task, "rb") as f:
        head = f.read(1024)
        f.seek(max(0, task.stat().st_size - 65536))
        tail = f.read()
    ok = b"PK\x03\x04" in head and b"PK\x05\x06" in tail and b"TF_LITE_PREFILL_DECODE" in tail and b"TOKENIZER_MODEL" in tail
    if not ok:
        raise PipelineError(f"{task.name} não tem a estrutura de um .task do MediaPipe")
    return task_entries(task)


# ----------------------------------------------------------------------------------------------
# Validação com inferência
# ----------------------------------------------------------------------------------------------

def chat_text(prompt: str) -> str:
    return GEMMA_START + GEMMA_PREFIX + prompt + GEMMA_SUFFIX


class TfliteRunner:
    """Geração gulosa direto no grafo TF Lite (assinaturas prefill_N / decode do litert-torch)."""

    def __init__(self, tflite_path: Path):
        import numpy as np
        try:
            from ai_edge_litert.interpreter import Interpreter
        except ImportError:  # versões antigas
            from tflite_runtime.interpreter import Interpreter  # type: ignore
        self.np = np
        self.interp = Interpreter(model_path=str(tflite_path))
        sigs = self.interp.get_signature_list()
        self.prefill = sorted((int(k.split("_")[1]), k) for k in sigs if re.fullmatch(r"prefill_\d+", k))
        if "decode" not in sigs or not self.prefill:
            raise PipelineError(f"assinaturas inesperadas no TF Lite: {list(sigs)}")
        self.decode = self.interp.get_signature_runner("decode")
        dd = self.decode.get_input_details()
        self.kv_names = sorted(n for n in dd if n.startswith("kv_cache"))
        self.kv_len = int(dd["mask"]["shape"][-1]) if "mask" in dd else None
        self.mask_min = np.finfo(np.float32).min

    def _kv_init(self, details):
        np = self.np
        return {n: np.zeros(details[n]["shape"], dtype=details[n]["dtype"]) for n in self.kv_names}

    def _mask(self, rows, positions, kv_len):
        np = self.np
        m = np.full((1, 1, rows, kv_len), self.mask_min, dtype=np.float32)
        for i, p in enumerate(positions):
            m[0, 0, i, : p + 1] = 0.0
        return m

    def generate(self, ids: list[int], stop_ids: set[int], max_new: int) -> tuple[list[int], float, float]:
        np = self.np
        n = len(ids)
        fit = [(l, s) for l, s in self.prefill if l >= n]
        if not fit:
            raise PipelineError(f"prompt de {n} tokens maior que o maior prefill ({self.prefill[-1][0]})")
        plen, sig = fit[0]
        runner = self.interp.get_signature_runner(sig)
        details = runner.get_input_details()
        kv = self._kv_init(details)
        kv_len = self.kv_len or int(details[self.kv_names[0]]["shape"][1])
        tokens = np.zeros((1, plen), dtype=np.int32)
        tokens[0, :n] = ids
        inputs = {"tokens": tokens, "input_pos": np.arange(plen, dtype=np.int32), **kv}
        if "mask" in details:
            inputs["mask"] = self._mask(plen, range(plen), kv_len)
        t0 = time.time()
        out = runner(**inputs)
        logits = out["logits"]
        if logits.shape[1] != plen:
            raise PipelineError(f"formato de logits inesperado no prefill: {logits.shape}")
        kv = {k: v for k, v in out.items() if k.startswith("kv_cache")}
        nxt = int(np.argmax(logits[0, n - 1]))
        t_first = time.time() - t0
        gen = [nxt]
        pos = n
        t1 = time.time()
        while nxt not in stop_ids and len(gen) < max_new and pos < kv_len - 1:
            dinputs = {"tokens": np.array([[nxt]], dtype=np.int32), "input_pos": np.array([pos], dtype=np.int32), **kv}
            if self.kv_len:
                dinputs["mask"] = self._mask(1, [pos], kv_len)
            o = self.decode(**dinputs)
            kv = {k: v for k, v in o.items() if k.startswith("kv_cache")}
            nxt = int(np.argmax(o["logits"][0, -1]))
            gen.append(nxt)
            pos += 1
        return gen, t_first, time.time() - t1


def validate(task: Path, hf_dir: Path | None, template: str | None, max_new: int, reference: bool, workdir: Path) -> dict:
    import sentencepiece as spm

    report: dict = {"task_entries": check_task_structure(task)}
    with zipfile.ZipFile(task) as z:
        tfl = workdir / "bundled.tflite"
        with z.open("TF_LITE_PREFILL_DECODE") as src, open(tfl, "wb") as out:
            shutil.copyfileobj(src, out, 1 << 20)
        tok = workdir / "bundled_tokenizer.model"
        with z.open("TOKENIZER_MODEL") as src, open(tok, "wb") as out:
            shutil.copyfileobj(src, out)
    sp = spm.SentencePieceProcessor(model_file=str(tok))
    stop_ids = {sp.piece_to_id(t) for t in GEMMA_STOPS}
    runner = TfliteRunner(tfl)
    report["prefill_signatures"] = [l for l, _ in runner.prefill]
    report["kv_cache_len"] = runner.kv_len

    ref_model = ref_tok = None
    if reference and hf_dir is not None:
        try:
            import torch
            from transformers import AutoModelForCausalLM, AutoTokenizer
            ref_tok = AutoTokenizer.from_pretrained(str(hf_dir))
            ref_model = AutoModelForCausalLM.from_pretrained(str(hf_dir), torch_dtype=torch.float32).eval()
        except Exception as e:
            log(f"referência em PyTorch pulada ({e.__class__.__name__}: {e})")

    cases = []
    for i, facts in enumerate(SYNTHETIC_CASES):
        prompt = render_summary_prompt(template, facts)
        ids = sp.encode(chat_text(prompt).replace(GEMMA_START, "", 1))
        ids = [sp.piece_to_id(GEMMA_START)] + ids
        gen, t_first, t_dec = runner.generate(ids, stop_ids, max_new)
        stopped = gen[-1] in stop_ids
        text = sp.decode([t for t in gen if t not in stop_ids])
        ok, reason = output_guard(text, facts)
        case = {"case": i, "prompt_tokens": len(ids), "output_tokens": len(gen), "stopped": stopped,
                "guard_ok": ok, "guard_reason": reason, "text": guard_clean(text),
                "prefill_s": round(t_first, 2), "decode_tok_s": round((len(gen) - 1) / t_dec, 1) if t_dec > 0 and len(gen) > 1 else None}
        if ref_model is not None:
            import torch
            enc = torch.tensor([ids])
            with torch.no_grad():
                r = ref_model.generate(enc, max_new_tokens=max_new, do_sample=False,
                                       eos_token_id=list(stop_ids), pad_token_id=sp.piece_to_id("<pad>"))
            ref_ids = r[0, len(ids):].tolist()
            ref_text = sp.decode([t for t in ref_ids if t not in stop_ids])
            agree = 0
            for a, b in zip(gen, ref_ids):
                if a != b:
                    break
                agree += 1
            case.update({"reference_text": guard_clean(ref_text), "reference_guard_ok": output_guard(ref_text, facts)[0],
                         "first_token_match": bool(gen and ref_ids and gen[0] == ref_ids[0]),
                         "matching_prefix_tokens": agree,
                         "text_similarity": round(difflib.SequenceMatcher(None, guard_clean(text), guard_clean(ref_text)).ratio(), 3)})
        log(f"caso {i}: {'OK' if ok else 'REPROVADO'} ({reason}); {len(gen)} tokens; parou={stopped}")
        cases.append(case)
    n = len(cases)
    report["cases"] = cases
    report["guard_pass_rate"] = sum(c["guard_ok"] for c in cases) / n
    report["stop_rate"] = sum(c["stopped"] for c in cases) / n
    if ref_model is not None:
        report["reference_guard_pass_rate"] = sum(c["reference_guard_ok"] for c in cases) / n
        report["first_token_match_rate"] = sum(c["first_token_match"] for c in cases) / n
        report["mean_text_similarity"] = round(sum(c["text_similarity"] for c in cases) / n, 3)
    return report


# ----------------------------------------------------------------------------------------------
# Pacote
# ----------------------------------------------------------------------------------------------

def sha256_file(p: Path) -> str:
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def tool_versions() -> dict:
    from importlib import metadata
    out = {"python": sys.version.split()[0]}
    for pkg in ("litert-torch", "mediapipe", "torch", "transformers", "ai-edge-litert", "sentencepiece", "peft"):
        try:
            out[pkg] = metadata.version(pkg)
        except metadata.PackageNotFoundError:
            pass
    return out


def build_manifest(*, model_id: str, name: str, version: str, architecture: str, base_model: str | None,
                   quantization: str, capabilities: list[str], artifact: Path, max_tokens: int,
                   prompt_format: str | None, summary_template: str | None, generation: dict) -> dict:
    if not re.fullmatch(r"[a-z0-9][a-z0-9._-]{0,63}", model_id):
        raise PipelineError("--id deve ter só letras minúsculas, números, ponto, hífen ou sublinhado")
    return {
        "format_version": FORMAT_VERSION,
        "model": {"id": model_id, "name": name, "version": version, "architecture": architecture,
                  **({"base_model": base_model} if base_model else {}), "quantization": quantization,
                  "capabilities": capabilities},
        "runtime": {"name": RUNTIME, "artifact_format": "task", "min_version": "0.10.24", "backend": "cpu"},
        "artifact": {"path": artifact.name, "sha256": sha256_file(artifact), "size_bytes": artifact.stat().st_size},
        "context": {"max_tokens": max_tokens},
        "generation": generation,
        "prompt": {"format": prompt_format, "summary_template": summary_template},
        "app": {"min_version_code": MIN_APP_VERSION_CODE},
        "created_at": _dt.datetime.now(_dt.timezone.utc).replace(microsecond=0).isoformat(),
    }


def write_package(out_dir: Path, task: Path, manifest: dict, extras: dict[str, Path | str | dict]) -> Path:
    """Monta a pasta e o ZIP do pacote. O .task vai sem compressão (já é compactado; o app lê em fluxo)."""
    pkg = out_dir / PACKAGE_NAME
    if pkg.exists():
        shutil.rmtree(pkg)
    pkg.mkdir(parents=True)
    model_dst = pkg / manifest["artifact"]["path"]
    if task.resolve() != model_dst.resolve():
        shutil.copy2(task, model_dst)
    for name, content in extras.items():
        if name not in APP_TEXT_FILES:
            raise PipelineError(f"arquivo extra não aceito pelo app: {name}")
        dst = pkg / name
        if isinstance(content, Path):
            shutil.copy2(content, dst)
        elif isinstance(content, dict):
            dst.write_text(json.dumps(content, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        else:
            dst.write_text(content, encoding="utf-8")
    (pkg / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    names = sorted(p.name for p in pkg.iterdir() if p.name != "checksums.sha256")
    (pkg / "checksums.sha256").write_text("".join(f"{sha256_file(pkg / n)}  {n}\n" for n in names), encoding="utf-8")

    zpath = out_dir / f"{PACKAGE_NAME}.zip"
    tmp = zpath.with_suffix(".zip.part")
    with zipfile.ZipFile(tmp, "w") as z:
        # manifest primeiro: quem lê em fluxo descobre cedo o que vem
        order = ["manifest.json"] + [n for n in names if n != "manifest.json"] + ["checksums.sha256"]
        for n in order:
            comp = zipfile.ZIP_STORED if n.endswith(".task") else zipfile.ZIP_DEFLATED
            z.write(pkg / n, arcname=n, compress_type=comp)
    tmp.replace(zpath)
    return zpath


def verify_package(zpath: Path, app_version_code: int = MIN_APP_VERSION_CODE) -> dict:
    """Confere um Health_Gemma_Mobile.zip com as mesmas regras do app."""
    with tempfile.TemporaryDirectory() as td:
        files: dict[str, Path] = {}
        with zipfile.ZipFile(zpath) as z:
            folder = None
            for info in z.infolist():
                parts = safe_member_parts(info.filename)
                if info.is_dir() or parts[0] == "__MACOSX":
                    continue
                if len(parts) > 2:
                    continue
                if len(parts) == 2:
                    folder = folder or parts[0]
                    if parts[0] != folder:
                        continue
                name = parts[-1]
                if not name.endswith(".task") and name not in APP_TEXT_FILES:
                    continue
                if not SAFE_NAME.fullmatch(name):
                    raise PipelineError(f"nome inseguro: {name}")
                dst = Path(td) / name
                with z.open(info) as src, open(dst, "wb") as out:
                    shutil.copyfileobj(src, out, 1 << 20)
                files[name] = dst
        if "manifest.json" not in files:
            raise PipelineError("manifest.json ausente")
        m = json.loads(files["manifest.json"].read_text())
        if m.get("format_version", 0) > FORMAT_VERSION:
            raise PipelineError("format_version mais novo que o suportado")
        if m["runtime"]["name"] != RUNTIME or m["runtime"]["artifact_format"] != "task":
            raise PipelineError("runtime não suportado pelo app")
        if m["app"]["min_version_code"] > app_version_code:
            raise PipelineError("exige versão mais nova do app")
        art = m["artifact"]["path"]
        if art not in files:
            raise PipelineError(f"{art} ausente")
        if sha256_file(files[art]) != m["artifact"]["sha256"]:
            raise PipelineError("SHA-256 do modelo não confere com o manifesto")
        sums = {}
        for line in files["checksums.sha256"].read_text().splitlines():
            if line.strip() and not line.startswith("#"):
                h, n = line.split(None, 1)
                sums[n.strip().lstrip("*")] = h.lower()
        for n, h in sums.items():
            if n not in files or sha256_file(files[n]) != h:
                raise PipelineError(f"checksum não confere: {n}")
        if art not in sums or "manifest.json" not in sums:
            raise PipelineError("checksums.sha256 não cobre o modelo e o manifesto")
        check_task_structure(files[art])
        st = m["prompt"].get("summary_template")
        if st and st not in files:
            raise PipelineError(f"{st} ausente")
        return m


# ----------------------------------------------------------------------------------------------
# Comandos
# ----------------------------------------------------------------------------------------------

def open_input(src: Path, work: Path) -> Path:
    if not src.exists():
        raise PipelineError(f"não encontrado: {src}")
    if src.is_file() and zipfile.is_zipfile(src):
        log(f"extraindo {src.name} …")
        return safe_extract(src, work / "input")
    if src.is_dir():
        return src
    raise PipelineError("a entrada deve ser uma pasta ou um .zip")


def cmd_inspect(a) -> int:
    with tempfile.TemporaryDirectory() as td:
        root = open_input(Path(a.source), Path(td))
        s = detect(root)
        info = {"kind": s.kind, "full_weights": str(s.full_dir) if s.full_dir else None,
                "lora_adapter": str(s.adapter_dir) if s.adapter_dir else None,
                "prompt": bool(s.prompt), "prompt_is_template": template_usable(s.prompt.read_text(encoding="utf-8")) if s.prompt else False,
                "report": bool(s.report), "versions": bool(s.versions), "notes": s.notes}
        if s.full_dir:
            info["check"] = check_full_weights(s.full_dir)
        print(json.dumps(info, ensure_ascii=False, indent=2))
    return 0


def cmd_convert(a) -> int:
    out = Path(a.out).resolve()
    out.mkdir(parents=True, exist_ok=True)
    work = Path(a.work).resolve() if a.work else out / "_work"
    work.mkdir(parents=True, exist_ok=True)
    root = open_input(Path(a.source), work)
    s = detect(root)
    for n in s.notes:
        log(n)
    if s.kind == "none":
        raise PipelineError("não achei pesos completos (config.json + *.safetensors) nem adaptador LoRA")

    if s.full_dir:
        log(f"pesos completos: {s.full_dir} (LoRA já incorporado; o adaptador não é reaplicado)")
        ckpt = s.full_dir
        lora_merged_here = False
    else:
        log(f"só o adaptador LoRA: {s.adapter_dir}; juntando ao modelo base (sem treino)")
        ckpt = merge_adapter(s.adapter_dir, a.base_model, work / "merged")
        lora_merged_here = True

    info = check_full_weights(ckpt)
    log(f"Gemma 3 {info['size']}: {info['num_layers']} camadas, hidden {info['hidden_size']}, vocab {info['vocab_size']}")
    if info["tensor_prefix"]:
        log(f"renomeando tensores com prefixo {info['tensor_prefix']!r}")
        ckpt = remap_prefix(ckpt, info["tensor_prefix"], work / "remapped")
    tok_info = check_tokenizer(ckpt)

    prompt_text = s.prompt.read_text(encoding="utf-8") if s.prompt else None
    template_ok = template_usable(prompt_text)
    if s.prompt and not template_ok:
        log("prompt.txt sem o marcador {fatos}: vai no pacote como referência; o app usa o prompt padrão dele")

    conv_py = a.convert_python or sys.executable
    bundle_py = a.bundle_python or sys.executable
    if a.tflite:
        tfl = Path(a.tflite)
        log(f"usando TF Lite já convertido: {tfl}")
    else:
        tfl = convert_to_tflite(ckpt, info["size"], work / "tflite", a.quantize, a.prefill, a.kv_cache, conv_py)
    task = bundle_task(tfl, ckpt / "tokenizer.model", work / "model.task", bundle_py)
    log(f".task: {task.stat().st_size / 2**20:.0f} MiB")

    validation = None
    if not a.skip_validation:
        validation = validate(task, ckpt, prompt_text if template_ok else None, a.max_new_tokens, not a.no_reference, work)
        log(f"validação: OutputGuard {validation['guard_pass_rate']:.0%}, parada correta {validation['stop_rate']:.0%}")
        failed = validation["guard_pass_rate"] < a.min_guard_pass or validation["stop_rate"] < 0.8
        if failed and not a.allow_failed_validation:
            (out / "conversion_report.json").write_text(json.dumps(validation, ensure_ascii=False, indent=2))
            raise PipelineError(f"validação reprovada (veja {out / 'conversion_report.json'})")

    versions = json.loads(s.versions.read_text()) if s.versions else {}
    version = a.version or versions.get("version") or versions.get("model_version") or _dt.date.today().strftime("%Y.%m.%d")
    manifest = build_manifest(
        model_id=a.id, name=a.name, version=str(version), architecture=f"gemma3-{info['size']}",
        base_model="google/gemma-3-1b-it" if info["size"] == "1b" else "google/gemma-3-270m-it",
        quantization=a.quantize, capabilities=a.capabilities, artifact=task, max_tokens=a.kv_cache,
        prompt_format="gemma", summary_template="prompt.txt" if template_ok else None,
        generation={"temperature": 0.2, "top_k": 20, "random_seed": 7, "max_output_tokens": a.max_output_tokens})
    conversion = {"source_kind": s.kind, "lora_merged_by_pipeline": lora_merged_here, "checkpoint": info,
                  "tokenizer": tok_info, "quantize": a.quantize, "prefill_seq_lens": a.prefill, "kv_cache_max_len": a.kv_cache,
                  "tools": tool_versions(), "validation": validation}
    extras: dict = {"conversion_report.json": conversion}
    if s.prompt:
        extras["prompt.txt"] = s.prompt
    if s.report:
        extras["report.json"] = s.report
    if s.versions:
        extras["versions.json"] = s.versions
    zpath = write_package(out, task, manifest, extras)
    verify_package(zpath)
    log(f"pacote pronto e conferido: {zpath} ({zpath.stat().st_size / 2**20:.0f} MiB)")
    if not a.keep_work and not a.work:
        shutil.rmtree(work, ignore_errors=True)
    return 0


def cmd_package_task(a) -> int:
    task = Path(a.task)
    entries = check_task_structure(task)
    log(f".task conferido ({len(entries)} entradas: {', '.join(entries)})")
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    prompt = Path(a.prompt) if a.prompt else None
    template_ok = template_usable(prompt.read_text(encoding="utf-8")) if prompt else False
    manifest = build_manifest(
        model_id=a.id, name=a.name, version=a.version, architecture=a.architecture, base_model=a.base_model,
        quantization=a.quantization, capabilities=a.capabilities, artifact=task, max_tokens=a.max_tokens,
        prompt_format=a.prompt_format, summary_template="prompt.txt" if template_ok else None,
        generation={"temperature": 0.2, "top_k": 20, "random_seed": 7, "max_output_tokens": a.max_output_tokens})
    manifest["artifact"]["path"] = "model.task"
    extras: dict = {"conversion_report.json": {"source_kind": "task", "tools": tool_versions()}}
    for name, p in (("prompt.txt", prompt), ("report.json", a.report), ("versions.json", a.versions)):
        if p:
            extras[name] = Path(p)
    zpath = write_package(out, task, manifest, extras)
    verify_package(zpath)
    log(f"pacote pronto e conferido: {zpath}")
    return 0


def cmd_verify(a) -> int:
    m = verify_package(Path(a.package), a.app_version_code)
    print(json.dumps({"ok": True, "model": m["model"], "artifact": m["artifact"]}, ensure_ascii=False, indent=2))
    return 0


def caps(s: str) -> list[str]:
    out = [c.strip() for c in s.split(",") if c.strip()]
    if not out or any(c not in ("summary", "chat") for c in out):
        raise argparse.ArgumentTypeError("use summary e/ou chat, separados por vírgula")
    return out


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0], formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)

    i = sub.add_parser("inspect", help="mostra o que há na pasta/ZIP (sem converter)")
    i.add_argument("source")
    i.set_defaults(fn=cmd_inspect)

    c = sub.add_parser("convert", help="converte pesos de treino em Health_Gemma_Mobile.zip")
    c.add_argument("source", help="pasta ou ZIP do backup (Health_Gemma/)")
    c.add_argument("--out", required=True)
    c.add_argument("--work", help="pasta de trabalho (padrão: <out>/_work, apagada no fim)")
    c.add_argument("--keep-work", action="store_true")
    c.add_argument("--id", default="health-gemma")
    c.add_argument("--name", default="Health Gemma")
    c.add_argument("--version", help="padrão: versions.json ou a data de hoje")
    c.add_argument("--capabilities", type=caps, default=["summary"],
                   help="summary (padrão: especializado em resumos) ou summary,chat")
    c.add_argument("--quantize", choices=QUANT_CHOICES, default=DEFAULT_QUANT)
    c.add_argument("--prefill", type=int, action="append", help=f"tamanhos de prefill (padrão {DEFAULT_PREFILL})")
    c.add_argument("--kv-cache", type=int, default=DEFAULT_KV_CACHE, help="contexto total entrada+saída")
    c.add_argument("--max-output-tokens", type=int, default=256)
    c.add_argument("--base-model", help="modelo base para juntar o LoRA (só sem pesos completos)")
    c.add_argument("--tflite", help="pula a conversão e usa este .tflite")
    c.add_argument("--convert-python", help="python do ambiente com litert-torch")
    c.add_argument("--bundle-python", help="python do ambiente com mediapipe")
    c.add_argument("--skip-validation", action="store_true")
    c.add_argument("--no-reference", action="store_true", help="não compara com o modelo em PyTorch")
    c.add_argument("--max-new-tokens", type=int, default=160)
    c.add_argument("--min-guard-pass", type=float, default=0.8)
    c.add_argument("--allow-failed-validation", action="store_true")
    c.set_defaults(fn=cmd_convert)

    t = sub.add_parser("package-task", help="empacota um .task já pronto")
    t.add_argument("task")
    t.add_argument("--out", required=True)
    t.add_argument("--id", required=True)
    t.add_argument("--name", required=True)
    t.add_argument("--version", default=_dt.date.today().strftime("%Y.%m.%d"))
    t.add_argument("--architecture", default="?")
    t.add_argument("--base-model")
    t.add_argument("--quantization", default="?")
    t.add_argument("--capabilities", type=caps, default=["summary", "chat"])
    t.add_argument("--prompt-format", choices=["gemma", "chatml"])
    t.add_argument("--max-tokens", type=int, default=1024)
    t.add_argument("--max-output-tokens", type=int, default=256)
    t.add_argument("--prompt")
    t.add_argument("--report")
    t.add_argument("--versions")
    t.set_defaults(fn=cmd_package_task)

    v = sub.add_parser("verify", help="confere um pacote com as regras do app")
    v.add_argument("package")
    v.add_argument("--app-version-code", type=int, default=MIN_APP_VERSION_CODE)
    v.set_defaults(fn=cmd_verify)

    a = p.parse_args(argv)
    if getattr(a, "prefill", "x") is None:
        a.prefill = DEFAULT_PREFILL
    if a.cmd == "convert" and max(a.prefill) >= a.kv_cache:
        p.error("--prefill deve ser menor que --kv-cache")
    try:
        return a.fn(a)
    except PipelineError as e:
        log(f"ERRO: {e}")
        return 2


if __name__ == "__main__":
    sys.exit(main())
