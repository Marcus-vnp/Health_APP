# Protótipo: assistente de saúde com IA local (Gemma)

Branch: `prototipo-ia-gemma`. Experimental, separado do redesign.

## Ideia

O app **não** pede para a IA avaliar a saúde. A divisão é:

1. **Regras no código** (`InsightRules`) calculam os *fatos*: médias, comparações com o próprio histórico, dias sem registro. Não usam faixas clínicas e não dizem se um valor é bom ou ruim.
2. **O modelo de linguagem** (Gemma 3 1B, rodando no celular) só transforma esses fatos em um parágrafo legível. Ele não recebe os dados brutos.
3. **A conferência** (`OutputGuard`) lê o texto gerado antes de mostrar. Se aparecer um número que não está nos fatos, ou um termo de diagnóstico ou de julgamento ("normal", "insônia", "remédio"...), o texto é descartado e a tela explica o motivo.

Os fatos ficam sempre visíveis acima do resumo, para a pessoa conferir. Nada sai do celular.

```
Health Connect ─► StatsCalculator ─► InsightRules ─► fatos (texto) ─┬─► tela "Fatos da semana"
                                                                    └─► InsightPrompt ─► Gemma (MediaPipe, CPU)
                                                                                           │
                                                          tela "Resumo" ◄── OutputGuard ◄──┘
```

## A aba Assistente

Um chat na navegação principal. A pessoa pode tocar numa sugestão ("Resuma minha semana", "Como foi meu sono?"...) ou escrever uma pergunta.

- **Antes do modelo:** perguntas sobre doenças, sintomas, diagnósticos, remédios ou "é normal?" recebem uma resposta fixa, escrita por pessoas, e não vão para a IA (`TopicGuard`).
- **Sem memória:** cada pergunta recebe só os fatos da semana, sem o histórico da conversa. Isso cabe no contexto de um modelo pequeno e evita que um erro anterior contamine as respostas seguintes.
- **Depois do modelo:** a resposta passa pelo `OutputGuard`. Os números da pergunta também são aceitos. Uma resposta descartada mostra o motivo, e o texto original pode ser visto com um toque.
- **Transparência:** o botão (i) mostra os "Fatos usados", e a tela não mostra o nome do modelo.

## Arquivos

| Arquivo | O que faz |
|---|---|
| `insights/Insights.kt` | `InsightRules` (fatos), `InsightPrompt` (resumo), `ChatPrompt` (pergunta), `TopicGuard` (filtro da pergunta), `OutputGuard` (conferência e reparo de acentos) |
| `insights/LocalLlm.kt` | `ModelStore` (arquivo do modelo) e `LocalLlm` (MediaPipe: carregar, formato de conversa, gerar em streaming, parar, cancelar) |
| `insights/AssistantViewModel.kt` | Mensagens, fatos, estado do modelo |
| `insights/AssistantFragment.kt`, `res/layout/fragment_assistant.xml` | Aba Assistente |
| `test/.../insights/InsightsTest.kt` | 14 testes: regras, prompts, filtro, conferência, acentos |

Dependência nova: `com.google.mediapipe:tasks-genai:0.10.35`. Ela traz ~100 MB de código nativo por arquitetura, por isso o APK passou a incluir só `arm64-v8a` (celulares) e `x86_64` (emulador).

## Problemas encontrados no teste e corrigidos

- **A geração não parava.** Muitos arquivos `.task` vêm sem o formato de conversa (`has_prompt_templates: 0` no log), e o modelo gerava até o limite. Agora o app descobre o formato pelo vocabulário do modelo (Gemma ou ChatML) e o aplica. Como segurança extra, para no primeiro marcador de fim ou no tamanho máximo.
- **Acentos quebrados** ("parÃ¡grafo"). O motor às vezes entrega um caractere acentuado em pedaços; o app junta os pedaços de volta antes de mostrar.

## Como instalar o modelo

O modelo não vai dentro do APK: tem ~500 MB e a licença do Gemma exige que cada pessoa aceite os termos.

1. Crie uma conta no Hugging Face e aceite a licença em <https://huggingface.co/litert-community/Gemma3-1B-IT>.
2. Baixe `Gemma3-1B-IT_multi-prefill-seq_q4_ekv2048.task` (quantizado em 4 bits, contexto de 2048 tokens).
3. Coloque no celular de um destes jeitos:
   - no app: Estatísticas › Resumo com IA › **Escolher modelo** e selecione o arquivo baixado; ou
   - pelo PC: `adb push Gemma3-1B-IT_multi-prefill-seq_q4_ekv2048.task /sdcard/Android/data/com.example.health_app/files/models/`

Qualquer modelo `.task` compatível com o MediaPipe funciona (por exemplo, Qwen 2.5 0,5B ou 1,5B do `litert-community`, que não pedem licença). O formato `.litertlm` não é aceito por esta biblioteca.

## Limites conhecidos

- Em um celular com 4 GB de RAM, carregar o modelo leva alguns segundos e a geração pode levar de 10 a 40 s. Roda na CPU de propósito: a GPU varia muito entre aparelhos.
- Modelos de 1B erram com frequência. A conferência barra os erros perigosos (números inventados, diagnóstico), mas o texto pode sair repetitivo ou estranho.
- A lista de termos proibidos é simples (radicais sem acento). Ela pode barrar frases inofensivas, como "volte ao normal", e deixar passar paráfrases.
- Não há avaliação de qualidade com usuários. Para IHC, vale testar se as pessoas leem os fatos ou confiam só no texto da IA.

## Status do teste

| Item | Status |
|---|---|
| Build e testes unitários (22) | ✅ |
| Aba Assistente no aparelho, com um modelo aberto de teste (0,5B) | ✅ geração termina e passa na conferência; perguntas sem dado respondem "Não tenho esse dado nos seus registros." |
| Reparo de acentos no aparelho | ⏳ instalado, ainda não reconferido na tela |
| Com o Gemma 3 1B | ⏳ precisa do arquivo (licença no Hugging Face) |
| Com dados de saúde reais ou simulados | ⏳ o aparelho de teste não tem registros |
