# Pipeline de modelos do Health_APP

Converte o modelo treinado (Gemma 3 1B + LoRA, salvo no Google Drive) num pacote que o app
importa em **Ajustes › Modelos de IA**, sem mudar o código Android a cada treino.

```
Colab/Linux                                      Celular (offline)
Health_Gemma/ (merged_hf, adapter, ...)          Ajustes › Modelos de IA › Importar
  └─ convert_health_gemma.py convert  ──zip──▶     confere SHA-256, manifesto, runtime
       litert-torch → .tflite INT4                  instala em pasta temporária
       mediapipe bundler → model.task               testa (dados fictícios) e ativa
       validação com inferência
       Health_Gemma_Mobile.zip
```

## 1. Por que este caminho (auditoria)

- O app usa **MediaPipe LLM Inference `tasks-genai` 0.10.35** (CPU). Esse runtime lê bundles `.task`:
  um ZIP com o grafo TF Lite (`TF_LITE_PREFILL_DECODE`), o tokenizer SentencePiece
  (`TOKENIZER_MODEL`) e os metadados (`METADATA`). Renomear `.safetensors` para `.task` não funciona.
- **Gemma 3 1B é suportado** nesse runtime: o Google publica o Gemma 3 1B INT4 em `.task`, e o
  caminho oficial de conversão de pesos próprios é:
  1. `litert-torch` (antigo `ai-edge-torch`) ≥ 0.8, exemplo
     `litert_torch.generative.examples.gemma3.convert_gemma3_to_tflite`, que lê direto o
     `model.safetensors` do Hugging Face (nomes `model.layers.N...`) e quantiza;
  2. `mediapipe.tasks.python.genai.bundler.BundleConfig` + `create_bundle`, que junta o
     `.tflite` e o `tokenizer.model` com `<bos>`, paradas `<eos>`/`<end_of_turn>` e os marcadores
     de conversa do Gemma.
- O conversor antigo do MediaPipe (`mediapipe.tasks.python.genai.converter`) **não** suporta
  Gemma 3; por isso ele não é usado.
- O script `convert` conferiu esses módulos no pacote `litert-torch` 0.10.0 (as opções de
  quantização são `dynamic_int4_block32`, `dynamic_int4_block128`, `dynamic_int8`,
  `weight_only_int8`, `fp16` e `none`).

### Comparação de runtimes

| | MediaPipe `.task` (escolhido) | LiteRT-LM `.litertlm` | llama.cpp GGUF |
|---|---|---|---|
| Já integrado no app | sim | não (troca de dependência) | não (JNI/NDK próprio) |
| Gemma 3 1B | sim, conversor oficial | sim | sim |
| Tamanho INT4 (1B) | ~650–711 MB¹ | semelhante | ~0,7–0,8 GB (Q4) |
| RAM de pico (1B INT4) | ~1,3–1,4 GB¹ | semelhante | semelhante |
| Velocidade CPU (1B INT4) | 41–43 tok/s num Snapdragon 8 Elite¹ | semelhante | semelhante |

¹ Tabela do README do exemplo Gemma 3 do `litert-torch` (não medido neste projeto).

Conclusão: o runtime atual atende o Gemma 3 1B; não há motivo para trocar agora. O manifesto
registra o runtime (`runtime.name`), então outro runtime pode ser adicionado depois sem mudar o
formato do pacote; o app recusa com mensagem clara qualquer runtime que não suporta.

Para o Galaxy A07 (4 GB), o padrão é `dynamic_int4_block32` com contexto de 1.280 tokens
(entrada + saída) e prefill de 128/512: o app usa ~1 GB a mais quando o modelo está carregado.

## 2. Converter no Google Colab

1. Abra `Health_Gemma_Convert.ipynb` no Colab (Arquivo › Fazer upload de notebook).
2. Rode as células: monta o Drive, instala as dependências e chama o script com a pasta
   `MyDrive/Health_Gemma`.
3. O resultado fica em `MyDrive/Health_Gemma_Mobile/Health_Gemma_Mobile.zip` (~0,7 GB).

GPU não é necessária. Use um ambiente com **≥ 12 GB de RAM** (a conversão carrega o modelo em
float32). A conversão leva de 10 a 30 minutos.

Ou, em qualquer Linux:

```bash
python -m venv venv && . venv/bin/activate
pip install -r requirements-convert.txt
python convert_health_gemma.py inspect  /caminho/Health_Gemma          # só olha, não converte
python convert_health_gemma.py convert  /caminho/Health_Gemma --out saida
python convert_health_gemma.py verify   saida/Health_Gemma_Mobile.zip  # mesmas regras do app
```

Se `litert-torch` e `mediapipe` brigarem por dependências, instale o `mediapipe` num segundo
ambiente e passe `--bundle-python /caminho/venv-mediapipe/bin/python`.

### O que o `convert` faz

1. **Entrada**: pasta ou ZIP. ZIPs são extraídos com proteção contra Zip Slip e bombas.
2. **Detecção**: procura `config.json` + `*.safetensors` (pesos completos) e
   `adapter_config.json` + `adapter_model.*` (LoRA). **Pesos completos têm prioridade** e já
   têm o LoRA incorporado: o adaptador é ignorado, nunca reaplicado. Só sem pesos completos o
   LoRA é juntado ao modelo base com `peft.merge_and_unload()` (sem treino; precisa de
   `HF_TOKEN` com a licença do Gemma aceita).
3. **Conferências**: arquitetura `gemma3_text` 1B (ou 270M), nomes dos tensores, ausência de
   tensores LoRA soltos, marcadores `<start_of_turn>`/`<end_of_turn>` no `tokenizer.model`,
   tokens adicionados no treino e concordância entre `tokenizer.json` e `tokenizer.model`.
4. **Conversão + quantização** (INT4 por padrão) com o conversor oficial.
5. **Bundle `.task`** com o bundler oficial.
6. **Validação** (o pacote não é gerado se reprovar; `--allow-failed-validation` força):
   - estrutura do `.task` igual à que o app confere;
   - geração gulosa direto no grafo TF Lite **extraído do `.task`** (o mesmo arquivo que vai
     para o celular), com 5 conjuntos de fatos **sintéticos** no formato do app e o mesmo
     prompt do app (ou o `prompt.txt` do treino, se tiver o marcador `{fatos}`);
   - conferência de cada texto com uma cópia em Python do OutputGuard do app;
   - parada correta em `<end_of_turn>`;
   - comparação com o modelo original em PyTorch (primeiro token, prefixo comum, similaridade),
     a menos que `--no-reference`.
   Critérios padrão: ≥ 80% aprovados no OutputGuard (`--min-guard-pass`) e ≥ 80% com parada.
7. **Pacote** `Health_Gemma_Mobile.zip` + `conversion_report.json` com versões das ferramentas e
   resultados da validação.

## 3. Formato do pacote (versão 1)

```
Health_Gemma_Mobile.zip
├── manifest.json
├── model.task              (sem compressão: o app lê em fluxo)
├── prompt.txt              (opcional)
├── report.json             (opcional: relatório do treino)
├── versions.json           (opcional)
├── conversion_report.json  (opcional)
└── checksums.sha256        (obrigatório; formato do sha256sum)
```

Também é aceito o ZIP com esses arquivos dentro de uma única pasta.

`manifest.json`:

```json
{
  "format_version": 1,
  "model": {
    "id": "health-gemma",
    "name": "Health Gemma",
    "version": "2026.12.10",
    "architecture": "gemma3-1b",
    "base_model": "google/gemma-3-1b-it",
    "quantization": "dynamic_int4_block32",
    "capabilities": ["summary"]
  },
  "runtime": {"name": "mediapipe-llm-inference", "artifact_format": "task", "min_version": "0.10.24", "backend": "cpu"},
  "artifact": {"path": "model.task", "sha256": "<64 hex>", "size_bytes": 711000000},
  "context": {"max_tokens": 1280},
  "generation": {"temperature": 0.2, "top_k": 20, "random_seed": 7, "max_output_tokens": 256},
  "prompt": {"format": "gemma", "summary_template": "prompt.txt"},
  "app": {"min_version_code": 2},
  "created_at": "2026-12-10T12:00:00+00:00"
}
```

| Campo | Uso no app |
|---|---|
| `format_version` | maior que o suportado → "atualize o app" |
| `model.id` + `model.version` | pasta de instalação (`<id>-<version>`); mesma versão reinstalada substitui a anterior |
| `model.capabilities` | sem `chat`, perguntas livres recebem os registros encontrados (resposta do app, sem IA); `summary` usa o modelo |
| `runtime.*` | só `mediapipe-llm-inference` / `task` é aceito; `backend` `cpu` (padrão) ou `gpu` |
| `artifact.sha256` | conferido durante a cópia; diferente → recusa |
| `context.max_tokens` | `setMaxTokens` do MediaPipe (256–4096); o app corta fatos até o prompt caber |
| `generation.*` | temperatura, top-k, top-p, semente e saída reservada |
| `prompt.format` | `gemma` ou `chatml`; ausente → o app detecta pelo vocabulário |
| `prompt.summary_template` | prompt do treino, usado só se tiver `{fatos}`/`{{fatos}}`/`{facts}` |
| `app.min_version_code` | maior que o `versionCode` do app → recusa |

### Prompt importado e restrições

O `prompt.txt` nunca substitui as restrições do app:

- só é usado no **resumo**, e só se tiver o marcador de fatos; os fatos são os calculados pelo app;
- as regras obrigatórias (usar só os fatos; não diagnosticar, não julgar valores, não recomendar
  remédios) que faltarem no texto importado são acrescentadas no início;
- TopicGuard (antes) e OutputGuard (depois) continuam valendo para qualquer modelo; só o texto
  aprovado pelo OutputGuard aparece na tela.

## 4. Importação no app

Ajustes › Modelos de IA › **Importar modelo** abre o seletor do sistema (Storage Access
Framework): Downloads, cartão, **Google Drive** (se o app do Drive estiver instalado) etc. O app
não tem permissão de internet, não usa OAuth nem guarda credenciais: o Drive só entrega o arquivo
escolhido. Perguntas, respostas e dados de saúde nunca saem do aparelho.

Aceita:
- `Health_Gemma_Mobile.zip` (recomendado);
- um `.task` avulso (o app gera um manifesto básico: arquitetura e quantização "não informadas");
- `.task` copiado por `adb push` para `Android/data/com.example.health_app/files/models/`
  (adotado automaticamente na próxima abertura da tela).

Recusa com mensagem própria: ZIP/arquivo com `.safetensors`/`config.json` (pesos de treino: rode
este pipeline), adaptador LoRA, `.litertlm`/`.gguf`/`.tflite`, manifesto inválido, SHA-256
divergente, caminhos perigosos, mais de 64 arquivos, expansão > 50× o tamanho compactado,
arquivo > 6 GiB, falta de espaço (sempre ficam 256 MiB livres).

Segurança da instalação: tudo é extraído em `models/.staging/<uuid>/`, conferido, e só então
renomeado para `models/<id>-<versão>/`. O modelo ativo **não muda** numa importação; ele muda
só quando você escolhe (com teste opcional). Se o teste falhar, o anterior continua.
Cancelar apaga a pasta temporária.

**Testar** carrega o modelo, escreve um resumo com fatos fictícios e mostra: tempo de carga,
RAM acrescentada, tempo até o primeiro trecho, tokens/s, memória do app e livre no aparelho, e
se o texto passou no OutputGuard.

## 5. Testes

```bash
cd tools/model_pipeline && python3 test_pipeline.py -v     # pipeline (sem torch)
./gradlew testDebugUnitTest                                  # app: manifesto, ZIP seguro, prompt
```
