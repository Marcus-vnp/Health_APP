# Auditoria de UX — Health_APP

Auditoria da versão anterior ao redesign (commit `fae16a8`). Severidade segundo a escala de Nielsen:
**0** não é problema · **1** cosmético · **2** menor · **3** maior · **4** catástrofe.

Evidências: código-fonte e capturas reais em `docs/capturas/antes/` (Samsung SM-A075M, Android 16, tema escuro, sem dados no Health Connect).

## Arquitetura encontrada

- **UI em Views/XML** (`AppCompatActivity` + layouts XML + Material Components 1.10). **Não há Jetpack Compose** no projeto. O redesign manteve Views e Material 3 para Views, conforme a orientação de não impor reescrita.
- Camada de dados: `HealthRepository` (Health Connect), `StatsCalculator` (cálculos puros), `LoadState` (estados), `PdfExporter` + `ReportPdfBuilder` (relatório PDF via MediaStore). Toda essa camada foi preservada.
- Não havia ViewModels: cada Activity consultava o repositório direto no `lifecycleScope`.
- Permissões pedidas em tempo de execução: apenas leitura de passos, frequência cardíaca, sono e SpO₂ (`HealthConfig.REQUIRED_PERMISSIONS`).

## Problemas encontrados

| # | Problema | Heurística / critério | Sev. | Evidência | Solução aplicada |
|---|---|---|---|---|---|
| 1 | O app exigia **todas** as 4 permissões; sem elas, o usuário ficava preso no onboarding e não havia "Agora não". | H3 Controle e liberdade | 4 | `MainActivity.hasAccess()` usava `containsAll` e redirecionava ao onboarding; captura `01_boas_vindas.png` | Onboarding com "Agora não"; o app funciona com acesso parcial ou sem acesso, e cada card mostra "Sem permissão" com ação para liberar. |
| 2 | "Passos (hoje)" mostrava **0** quando não havia registro. | H2 / integridade do dado | 3 | `readStepsToday` fazia `?: 0L`; captura `02_resumo_de_hoje.png` | `loadStepsToday()` devolve `Empty` → "— Sem registros · hoje". O 0 real continua 0. |
| 3 | A seta ← das telas Atividade física, Frequência cardíaca e Sono **não fazia nada**. | H3, H4 | 3 | `setupToolbar()` era importada, mas nunca chamada nessas Activities | `BaseActivity.setupToolbar()` em todas as telas de detalhe. |
| 4 | O tema escuro **descartava a paleta do app**: `values-night/themes.xml` redefinia o tema sem cores e o app caía no roxo padrão do Material. | H4 Consistência | 2 | Comparar `values/themes.xml` com `values-night/themes.xml`; capturas | Tema DayNight único; cores por `values/colors.xml` e `values-night/colors.xml`. |
| 5 | Erros mostravam a mensagem técnica da exceção ("Não foi possível ler os dados: java.lang…"). | H9 | 3 | `common_error` com `%1$s` = `e.message` | `StateController`: mensagem humana + "Tentar de novo" + "Ajuda". |
| 6 | O estado "sem permissão" mandava "abrir o app novamente", sem ação real. | H9, H3 | 3 | `common_no_permission` | Botão "Gerenciar acesso", que abre o pedido oficial do Health Connect; se o sistema não mostrar o pedido, um Snackbar oferece "Abrir configurações". |
| 7 | Cards grandes de "Comentário da IA" com recurso inexistente ocupavam o espaço nobre de todas as telas. | H8 Estética minimalista | 2 | Todas as capturas | Removidos. |
| 8 | Gráficos sem eixo Y, sem unidade, sem seleção e **sem alternativa textual**; inacessíveis ao TalkBack. | Acessibilidade (WCAG 1.1.1, 1.4.1) | 3 | `BarChartView`/`DotChartView` antigos | Eixo Y rotulado, grade, unidade, toque mostra o valor, nós virtuais para TalkBack (`ExploreByTouchHelper`), botão "Ver em lista" e descrição-resumo. |
| 9 | Ausência de dado e zero eram indistinguíveis no gráfico de passos: um dia sem retorno do Health Connect sumia do eixo. | H2 | 2 | `loadSteps` usava só os buckets retornados | `StatsCalculator.fillDays()` cria um item por dia (null = sem registro); o 0 aparece como traço na base. Nota explicativa na tela. |
| 10 | O SpO₂ do Início não dizia o período nem a data da medição (a consulta é dos últimos 7 dias). | H1, H2 | 2 | "Saturação de oxigênio (%)" sem data | Card: "última medição · hoje, 08:15" ou "· 07/12 08:15". Nova tela de detalhe com histórico e fonte. |
| 11 | "Sono médio (7 dias)" alternava silenciosamente entre sono efetivo e duração total. | H2 | 2 | `avgEffective ?: avgTotal` sem indicação | O card informa "· sono efetivo" ou "· duração total". |
| 12 | Não havia indicação de quando os dados foram lidos nem botão de atualizar; falhas eram silenciosas (`safe {}` → "--"). | H1, H9 | 3 | `MainActivity.refreshData` | `SyncStatus`: "Atualizado às HH:mm", "Atualizando…", "Falha ao atualizar. Mostrando dados de HH:mm" + botão Atualizar. Os últimos dados válidos são mantidos. |
| 13 | Com a checagem de mudanças falhando, o app relia tudo **a cada 3 s**. | Desempenho / bateria | 2 | `safe { hasNewChanges() } ?: true` | A falha na checagem não força releitura; fica a releitura por minuto. O token só acompanha os tipos liberados. |
| 14 | Sem navegação principal: tudo passava por "Ver estatísticas"; sem Ajustes, FAQ ou Relatórios. | H6, H7, H10 | 3 | Fluxo antigo | Navegação inferior (Início, Estatísticas, Relatórios, Ajustes); NavigationRail a partir de 600 dp. |
| 15 | Sem ajuda nem documentação. | H10 | 3 | — | Central de ajuda com busca, categorias e respostas expansíveis; atalho "Ajuda" nos estados de erro. |
| 16 | "Baixar Documento" gravava dados de saúde em Downloads e abria o PDF **sem confirmação**; não era possível cancelar; o erro não oferecia nova tentativa. | H5, H3, H9; privacidade | 3 | `StatsActivity.downloadPdf` | Tela Relatórios: período, conteúdo e destino explícitos; confirmação antes de salvar e antes de compartilhar; progresso com Cancelar; sucesso com Abrir/Compartilhar; falha com "Tentar de novo". |
| 17 | Sono: as 30 sessões e as médias semanais vinham em um único cartão gigante de texto corrido. | H8 | 2 | `activity_sleep.xml` antigo (linhas de texto em `llSessions`/`llWeekly`) | Resumo em blocos, gráfico por noite, médias semanais (só com ≥ 2 semanas) e sessões expansíveis por noite. |
| 18 | Cards com altura mínima fixa e GridLayout de 2 colunas fixas: os rótulos truncavam com fonte ampliada. | WCAG 1.4.4 / 1.4.10 | 2 | `activity_main.xml` antigo | `adaptColumns()`: 1 coluna quando largura ÷ escala de fonte < 300 dp; nenhuma altura fixa em texto. |
| 19 | Período do filtro 7/30 se perdia ao girar a tela e a consulta se repetia. | H7 | 1 | Sem ViewModel | `DetailViewModel` com `SavedStateHandle` (período e "ver em lista") e `StateFlow`. |
| 20 | Textos com "⚠️" e numeração manual no onboarding; explicação longa de 5 passos sobre como contornar o sistema. | H2, H8 | 1 | `01_boas_vindas.png` | Explicação por tipo de dado ("para quê"), aviso de somente leitura e um único botão oficial. |
| 21 | O manifesto declara permissões de **escrita** e tipos que o app não usa (exercício, distância, calorias). | Minimização de dados | 1 | `AndroidManifest.xml` | **Não alterado** (fora do escopo de UI e pode haver plano da equipe). Recomendação: remover as declarações não usadas. O app só *pede* as 4 de leitura. |
| 22 | `PdfExporter.saveWithMediaStore` usa API 29 sem `@RequiresApi` (erro de lint `NewApi`). | Robustez | 1 | Lint | Anotado com `@RequiresApi(Q)`; quem chama já verificava a versão. |

## Divergências de semântica verificadas (não alteradas)

- **Janelas diferentes no Início e nos detalhes**: o Início mostra o sono médio de 7 dias e o detalhe permite 7 ou 30; o SpO₂ do Início é a última medição de 7 dias e o detalhe mostra o histórico de 7 ou 30. Isso é intencional, e agora cada tela diz o período.
- **Média de passos** considera só os dias com registro (regra original de `StatsCalculator.steps`). Mantida e explicada na tela ("Considera só os N dias com registro") e no FAQ.
- **Dia mais movimentado** = maior média por dia da semana (regra original). Mantida.
- **Horário médio de sono** usa média circular (23:30 e 00:30 → 00:00). Mantido e coberto por teste.
- **Relatório PDF**: conteúdo e cálculos inalterados. Só mudou o fluxo de UI.
