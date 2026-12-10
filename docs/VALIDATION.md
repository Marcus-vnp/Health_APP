# Validação do redesign — Health_APP

Data: 09/12/2026. Ambiente: Linux, JDK 25, Gradle 9.6, AGP 9.5.3, compileSdk/targetSdk 37, minSdk 26.
Aparelho: Samsung SM-A075M, Android 16 (720 × 1600, densidade 300, fontScale 1,0), conectado por USB.

> **Legenda:** ✅ executado e aprovado · ⚠️ executado com ressalva · ⏳ não executado (motivo e como reproduzir).
> Nada abaixo é declarado como aprovado sem ter sido executado.

## 1. Build, testes e lint

| Tarefa | Resultado |
|---|---|
| `./gradlew assembleDebug` | ✅ compila sem erros |
| `./gradlew testDebugUnitTest` | ✅ 8 testes, 0 falhas (`StatsCalculatorTest` com 7, `ExampleUnitTest` com 1) |
| `./gradlew lintDebug` | ⚠️ 1 erro (`NewApi` em `PdfExporter`, já existente) **corrigido** com `@RequiresApi(Q)`; recursos sem uso removidos; aviso `DefaultLocale` corrigido. Restam avisos não bloqueantes (versões de dependências, `PluralsCandidate`, `UnusedAttribute` de `accessibilityHeading` em API < 28, `backup_rules` sem uso — já existentes). |
| Testes instrumentados | ⏳ o projeto não tem testes instrumentados; o aparelho perdeu a conexão USB várias vezes durante a sessão. |

Testes unitários cobrem: média de passos só com dias registrados; o 0 registrado entra na média e não vira ausência; períodos sem registro → estado vazio; dia mais movimentado; `fillDays` (um item por dia, null para ausência); horário médio de sono atravessando a meia-noite e sono efetivo indisponível sem estágios; estatísticas de SpO₂.

## 2. Checklist Nielsen H1–H10

| | Verificação | Onde | Status |
|---|---|---|---|
| H1 | Horário da última leitura, "Atualizando…", falha com horário dos dados exibidos, barra de progresso, estado das permissões (aviso + "x de 4" em Ajustes), progresso/sucesso/falha do PDF | `HomeFragment`, `SettingsFragment`, `ReportsFragment` | ✅ no código · ✅ Início visto no aparelho |
| H2 | "passos", "bpm", "6h 39min", datas locais; "Sem registros" em vez de 0; período em cada card; SpO₂ e sono efetivo explicados | strings, FAQ, notas das telas | ✅ |
| H3 | ← funcional em todos os detalhes; "Agora não" no onboarding; cancelar exportação; Cancelar nos diálogos; gerenciar permissões; voltar das abas leva ao Início | `BaseActivity`, `OnboardingActivity`, `ReportsFragment`, `MainActivity` | ✅ no código · ✅ voltar, Cancelar e "Agora não" vistos no aparelho |
| H4 | Material 3, mesmo ícone/cor por indicador em Início, Estatísticas, onboarding e gráficos; um único componente de estado | `DESIGN_SYSTEM.md` | ✅ |
| H5 | Confirmação antes de salvar e de compartilhar dados de saúde; botão Gerar desabilitado durante a geração; só períodos suportados (7/30) | `ReportsFragment`, `view_period_selector` | ✅ no código |
| H6 | Navegação com rótulos sempre visíveis; filtros visíveis; nome do indicador em cada card; ajuda contextual nos estados | `activity_main`, `view_state` | ✅ |
| H7 | Cards do Início como atalho para o detalhe; período e "ver em lista" preservados na rotação; toque duplo na aba volta ao topo; FAQ pesquisável | `DetailViewModel`, `MainActivity` | ✅ no código |
| H8 | Cards de "IA futura" removidos; cartão gigante do sono dividido; sem decoração | layouts | ✅ |
| H9 | Mensagens humanas sem texto de exceção; "Tentar de novo", "Gerenciar acesso", "Instalar ou atualizar", "Abrir configurações" (quando o sistema não mostra o pedido) | `StateViews.kt`, `BaseActivity` | ✅ no código |
| H10 | Central de ajuda com busca sem acento, categorias e itens expansíveis; atalho "Ajuda" em todos os estados de erro | `FaqActivity` | ✅ no código · ✅ FAQ visto no aparelho |

## 3. Acessibilidade

| Critério | Implementação | Status |
|---|---|---|
| Área de toque ≥ 48 × 48 dp | `minHeight=48dp` em botões, linhas de lista ≥ 56–64 dp, chips com `ensureMinTouchTargetSize` | ✅ no código |
| Contraste AA (texto 4,5:1, componentes/gráficos 3:1) nos dois temas | Ver `DESIGN_SYSTEM.md`; script abaixo | ✅ calculado |
| Escala de fonte do sistema | Todos os textos em sp; gráficos com rótulos em sp e altura mínima que cresce com a fonte; nenhum texto em altura fixa; grade com reflow para 1 coluna | ✅ no código · ⏳ fontScale 1,3/2,0 no aparelho |
| TalkBack: títulos | `accessibilityHeading` nos títulos de tela/seção (API 28+) | ✅ |
| TalkBack: cards | Card do Início lido como "Passos: 6.842 passos, hoje. Toque para ver detalhes." e anunciado como botão; blocos de valor lidos como um item | ✅ no código |
| TalkBack: gráficos | Descrição-resumo no gráfico; cada barra/ponto é um nó virtual com data e valor (`ExploreByTouchHelper`); alternativa "Ver em lista" | ✅ no código · ⏳ com TalkBack no aparelho |
| Estado expandido/recolhido | `stateDescription` no cabeçalho do FAQ e das sessões de sono | ✅ |
| Live regions | Texto de sincronização, seleção do gráfico, progresso/resultado do PDF, contagem do FAQ | ✅ |
| Cor não é a única forma de informação | Todo valor tem texto e unidade; o acento só reforça | ✅ |
| Redução de movimento | O app não usa animações próprias (expansão sem animação) | ✅ |
| Switch Access / teclado | Elementos clicáveis são focáveis; nós virtuais dos gráficos aceitam ACTION_CLICK | ⏳ no aparelho |

## 4. Privacidade (comportamento real auditado)

- Permissões solicitadas: só **leitura** de passos, frequência cardíaca, sono e SpO₂ (`HealthConfig`). Nenhuma é obrigatória.
- Manifesto final (merged) **sem `INTERNET`** — confirmado em `app/build/intermediates/merged_manifest/debug/.../AndroidManifest.xml`. A permissão `ACCESS_NETWORK_STATE` vem da biblioteca WorkManager (dependência existente, não usada pelo código do app).
- Logs: o novo código não registra valores de saúde. O `Log.e` antigo de `MainActivity` foi removido.
- O PDF só é gerado após confirmação, vai para Downloads via MediaStore (Android 10+) ou com `WRITE_EXTERNAL_STORAGE` só até a API 28 (regra existente), e só é compartilhado após uma segunda confirmação.
- Preferências guardadas (`SharedPreferences "app_prefs"`): só o tema e se o onboarding foi concluído. Nenhum dado de saúde.
- Recomendação não aplicada: remover do manifesto as permissões de escrita e de exercício/distância/calorias, que não são usadas (ver `UX_AUDIT.md` #21).

## 5. Testes manuais no aparelho

Capturas reais em `docs/capturas/depois/`. Capturas com **dados simulados** em `docs/capturas/depois_dados_simulados/`: o aparelho não tem registros no Health Connect, então, só para conferir os gráficos, foi usada uma simulação local temporária no `HealthRepository`. Ela foi **removida** antes de concluir e não faz parte do código (`grep -r MockData app/src` não encontra nada).

| Cenário | Status |
|---|---|
| Onboarding (explicação por dado, "Conectar", "Agora não") | ✅ `00_onboarding.png` |
| Conceder acesso → Início | ✅ |
| Início sem registros: "—" e "Sem registros · hoje/últimos 7 dias", nunca 0 | ✅ `01_inicio.png` |
| Grade do Início com 4 cards | ✅ depois da correção (bug do `GridLayout` encontrado no aparelho e substituído por `adaptColumns`) |
| Estatísticas, detalhes sem dados (estado vazio com "Tentar de novo" e "Ajuda"), Relatórios, Ajustes, FAQ | ✅ `02`–`09` |
| Confirmação antes de salvar o PDF | ✅ `10_relatorio_confirmar.png` (cancelado; o PDF não foi gerado no aparelho) |
| Troca de tema (diálogo, claro aplicado na hora, volta para Padrão do sistema) | ✅ `11`–`14` |
| fontScale 2,0: grade vira 1 coluna, textos sem corte | ✅ `15_inicio_fonte2.png` (escala restaurada para 1,0 depois) |
| Abertura a frio sempre no Início | ✅ |
| Gráfico de barras 7/30 dias, seleção por toque, "Ver em lista", dia sem registro vazio e dia com 0 como traço | ✅ (simulado) |
| Gráfico de pontos da FC com seleção; resumo por hora em lista | ✅ (simulado) |
| Sono: blocos, gráfico por noite, média semanal, sessões expansíveis | ✅ (simulado) |
| SpO₂: blocos e histórico com data e fonte | ✅ (simulado) |
| Ajustes feitos após as capturas simuladas: barra sem faixa de sobreposição na base, rótulos das pontas dos eixos sem corte, nome do app de origem em vez do pacote (`<queries>`), linha semanal sem repetir a duração | ⚠️ compilado e testado em unidade; **não reconferido no aparelho** (a conexão USB caiu) |
| Geração real do PDF, abrir e compartilhar; cancelamento; falha e "Tentar de novo" | ⏳ gerar em Relatórios › Gerar PDF › Salvar PDF; para simular falha, encher o armazenamento ou revogar o acesso a Downloads |
| Acesso parcial/negado/revogado | ⏳ Ajustes › Permissões do Health Connect › desligar um tipo → voltar; o card mostra "Sem permissão" e o aviso "Acesso parcial: 3 de 4" |
| Health Connect indisponível | ⏳ só em aparelho sem Health Connect |
| Rotação, 320 dp, NavigationRail em tela larga | ⏳ `adb shell wm size 640x1400`, girar o aparelho, ou emulador de tablet |
| TalkBack / Switch Access | ⏳ Configurações › Acessibilidade › TalkBack; percorrer Início › Atividade física › gráfico (cada barra é lida com data e valor) |

### Script de contraste

```python
def L(h):
    r,g,b=[int(h.lstrip('#')[i:i+2],16)/255 for i in (0,2,4)]
    f=lambda c:c/12.92 if c<=0.03928 else ((c+0.055)/1.055)**2.4
    return 0.2126*f(r)+0.7152*f(g)+0.0722*f(b)
def ratio(a,b):
    x,y=sorted([L(a),L(b)],reverse=True); return (x+0.05)/(y+0.05)
print(ratio('#C4B5FD','#1C202B'))  # 8.81
```

## 6. Mudanças e integrações preservadas

**Preservado sem mudança de comportamento:** consultas ao Health Connect (`loadAverageBpmToday`, `loadSteps`, `loadHeartRate`, `loadSleep`, `loadLatestOxygen`, `loadReport`), `StatsCalculator` (regras de média, dia mais movimentado, média circular, sono efetivo), `LoadState`, `PdfExporter`/`ReportPdfBuilder` (conteúdo do PDF idêntico), detecção de mudanças por token, tela de justificativa de permissões (intent `ACTION_SHOW_PERMISSIONS_RATIONALE` e alias `VIEW_PERMISSION_USAGE`).

**Acrescentado na camada de dados:** `loadStepsToday` (sem converter ausência em 0), `loadOxygen(days)` com fonte, `loadAccess()`, `StatsCalculator.fillDays` e `StatsCalculator.oxygen`, `OxygenReading.source` (opcional, com valor padrão).

**Arquivos alterados/criados:** veja `git status`. Resumo:
- Kotlin novo: `HealthApp`, `AppPreferences`, `HomeFragment`, `HomeViewModel`, `StatsFragment`, `ReportsFragment`, `ReportsViewModel`, `SettingsFragment`, `FaqActivity`, `OxygenActivity`, `DetailViewModels`, `ui/` (`BaseActivity`, `DetailActivity`, `StateViews`, `Components`, `Format`, `ChartBase`, `BarChartView`, `DotChartView`).
- Kotlin reescrito: `MainActivity`, `OnboardingActivity`, `StepsActivity`, `HeartRateActivity`, `SleepActivity`.
- Removido: `StatsActivity` (virou a aba Estatísticas + Relatórios), `UiHelpers.kt` (virou `ui/`), cards de IA.
- Recursos: tema, cores, dimensões, estilos, strings pt-BR, ícones, layouts novos, `menu/`, `layout-w600dp/`, `values-w600dp/`, `values-w840dp/`.
- Build: `viewBinding` e `buildConfig` ligados (sem dependências novas).
- Testes: `app/src/test/.../StatsCalculatorTest.kt`.
