# Health APP

Aplicativo Android, desenvolvido em Kotlin, que reúne métricas de saúde coletadas por dispositivos vestíveis (como smartwatches) por meio do **Health Connect**, apresenta estatísticas e históricos, exporta relatórios em **PDF** e oferece um **assistente de IA local** para consultar os próprios registros.

## Funcionalidades

- **Consulta e organização dos registros:** passos, frequência cardíaca, sono e saturação de oxigênio (SpO₂), lidos do Health Connect com verificação de permissões por tipo de dado.
- **Estatísticas e históricos:** médias, valores mínimos e máximos, dia da semana mais movimentado, médias semanais de sono, horários médios de dormir e acordar (média circular) e variação desses horários. As telas de detalhe permitem escolher o período e alternar entre gráfico e lista.
- **Atualização automática:** a tela inicial consulta o mecanismo de mudanças do Health Connect (a cada 3 s) e faz uma releitura completa a cada minuto.
- **Relatório em PDF:** gerado no próprio dispositivo com a API `PdfDocument`, com resumo, gráficos, tabelas de sessões de sono e médias semanais, e salvo na pasta Downloads.
- **Assistente de IA local:** responde a perguntas em português sobre os registros usando um modelo de linguagem executado no aparelho (MediaPipe LLM Inference), com recuperação de informações (RAG) sobre fatos calculados pelo app.
- **Extras:** onboarding, FAQ, tema claro/escuro e tela de gerenciamento de modelos de IA.

## Requisitos

| Item | Versão |
|---|---|
| Android | `minSdk` 26 (Android 8.0) · `targetSdk` 37 |
| Health Connect | instalado no aparelho (no Android 14 ou superior faz parte do sistema) |
| Android Studio | versão compatível com o AGP 9.5.3 |
| Android Gradle Plugin | 9.5.3 |
| Gradle (wrapper) | 9.6.0 |
| JDK | toolchain 25 (configurado em `gradle/gradle-daemon-jvm.properties`) |
| ABIs | `arm64-v8a` e `x86_64` (a biblioteca de IA inclui código nativo por arquitetura) |

## Como executar (Android Studio)

1. Instale o [Android Studio](https://developer.android.com/studio) em uma versão compatível com o Android Gradle Plugin 9.5.3 (use a mais recente estável).
2. Clone o repositório (`git clone https://github.com/Marcus-vnp/Health_APP.git`) ou use **File › New › Project from Version Control** e informe a URL do repositório.
3. Abra a pasta do projeto (**File › Open**) e aguarde a **sincronização do Gradle** terminar. O projeto usa o JDK 25 como toolchain; se o Android Studio apontar JDK ausente, configure-o em **Settings › Build, Execution, Deployment › Build Tools › Gradle › Gradle JDK**.
4. Escolha onde executar:
   - **Aparelho físico:** ative a depuração USB e conecte-o ao computador (arm64).
   - **Emulador:** crie um dispositivo em **Device Manager** com Android 8.0 (API 26) ou superior. O Health Connect precisa estar disponível na imagem (no Android 14 ou superior ele faz parte do sistema).
5. Selecione o módulo **app** na barra superior e clique em **Run** (▶).
6. Na primeira abertura, conceda as permissões de leitura dos quatro tipos de dado. Sem registros no Health Connect, as telas exibem o estado de dados ausentes.

## Como usar o assistente de IA

O modelo **não acompanha o aplicativo**. Para usar o assistente:

1. Obtenha um pacote de modelo (`Health_Gemma_Mobile.zip`) no drive disponibilizado aqui [`drive do modelo`](https://drive.google.com/file/d/1v6aM-FbGQ0SNb4VACJ9kniNGaaxYQu_c/view?usp=sharing)
3. Ative o modelo seguindo as instrucoes dentro do aplicativo (o teste prévio é opcional) e faça perguntas na aba do assistente.

A importação confere o `manifest.json`, o hash SHA-256 e a estrutura do arquivo antes de instalar. Se o modelo ativo não declarar a capacidade de conversa (`chat`), perguntas livres recebem os registros encontrados, montados pelo próprio app, sem texto gerado.

### Como o assistente funciona

1. `InsightRules` calcula fatos de forma determinística a partir dos registros.
2. `KnowledgeBase` transforma as estatísticas em pequenos documentos de texto (dia, semana, mês e resumo).
3. `Retriever` seleciona os mais relevantes para a pergunta, usando assunto, datas citadas (como "ontem" ou "05/12") e palavras, sem embeddings.
4. `TopicGuard` bloqueia perguntas sobre doenças, diagnósticos, sintomas e medicamentos antes de chegarem ao modelo.
5. `LocalLlm` gera a resposta no aparelho, e `OutputGuard` só a libera se os números vierem dos fatos fornecidos e não houver termos de diagnóstico ou julgamento.

O processamento é local: o manifesto do aplicativo não declara a permissão `INTERNET`.

## Estrutura do projeto

```
app/src/main/java/com/example/health_app/
├── data/        HealthRepository, StatsCalculator, modelos de dados e LoadState
├── insights/    regras de fatos, RAG, prompts, filtros e LocalLlm (assistente)
├── models/      importação, validação e gerenciamento dos modelos de IA
├── ui/          gráficos (barras e dispersão) e componentes de interface
├── PdfExporter.kt / ReportPdfBuilder.kt   exportação do relatório em PDF
└── *Fragment.kt, *Activity.kt, *ViewModel.kt   telas e estado
tools/model_pipeline/   conversão do Gemma 3 1B para o formato .task
```

## Tecnologias

Kotlin · Coroutines e `StateFlow` · Health Connect (`androidx.health.connect:connect-client`) · MediaPipe LLM Inference (`tasks-genai`) · `kotlinx.serialization` · Material Components · ViewBinding · `android.graphics.pdf.PdfDocument` · MediaStore
