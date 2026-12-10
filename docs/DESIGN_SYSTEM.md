# Design system — Health_APP

Implementado com **Material 3 para Views** (`Theme.Material3.DayNight.NoActionBar`, Material Components). O projeto usa XML e Views, não Compose: os "componentes" abaixo são layouts reutilizáveis com funções de ligação em Kotlin.

Direção visual: superfícies lisas, borda de 1 dp, nenhuma sombra, gradiente ou imagem decorativa. A cor fica reservada para identificar o indicador (ícone e gráfico) e para ações; números e textos ficam em cores neutras de alto contraste.

## Cores

Os tokens estão em `res/values/colors.xml` (claro) e `res/values-night/colors.xml` (escuro), e são mapeados para os papéis do Material em `res/values/themes.xml`. **Não** existe `values-night/themes.xml`: era ele que apagava a paleta no tema escuro.

| Token | Escuro | Claro | Uso |
|---|---|---|---|
| `hc_background` | `#101218` | `#F6F6F9` | Fundo da tela |
| `hc_surface` | `#1C202B` | `#FFFFFF` | Cards, barra de navegação |
| `hc_surface_high` | `#252A37` | `#EEEEF3` | Superfície elevada |
| `hc_on_surface` | `#F3F4F6` | `#16181F` | Texto principal |
| `hc_on_surface_variant` | `#ADB5C5` | `#4B5263` | Texto secundário, rótulos de eixo |
| `hc_outline` | `#7A8296` | `#767C8E` | Contorno de botões e eixo (≥ 3:1) |
| `hc_outline_variant` | `#2E3342` | `#E1E3EA` | Bordas de card e grade (decorativo) |
| `hc_primary` | `#C4B5FD` | `#5B3CC4` | Ações, item ativo |
| `hc_on_primary` | `#2A1A66` | `#FFFFFF` | Texto sobre primária |
| `hc_primary_container` | `#3A3358` | `#E9E3FB` | Indicador da navegação, botão tonal |
| `hc_activity` | `#6EE7B7` | `#047857` | Passos |
| `hc_heart` | `#FDA4AF` | `#BE123C` | Frequência cardíaca |
| `hc_sleep` | `#93B5FF` | `#1D4ED8` | Sono |
| `hc_oxygen` | `#67E8F9` | `#0E7490` | SpO₂ |
| `hc_error` | `#FFB4AB` | `#B3261E` | Falhas |
| `hc_warning_container` / `on_` | `#3D3420` / `#FFE7B3` | `#FFF1D6` / `#3D2A00` | Aviso de acesso parcial |

Os acentos pastel do escuro **não** são usados sobre branco: o tema claro tem versões escurecidas.

### Contraste verificado (WCAG 2.2)

Contraste calculado com a fórmula de luminância relativa da WCAG (script em `docs/VALIDATION.md`).

| Par | Escuro | Claro | Mínimo |
|---|---|---|---|
| Texto principal / superfície | 14,78 | 17,73 | 4,5 |
| Texto secundário / superfície | 7,90 | 7,82 | 4,5 |
| Primária / superfície | 8,81 | 7,27 | 4,5 |
| Texto sobre primária | 7,91 | 7,27 | 4,5 |
| Passos / superfície | 10,67 | 5,48 | 3 (gráfico) · 4,5 (texto) |
| Coração / superfície | 8,60 | 6,29 | idem |
| Sono / superfície | 7,97 | 6,70 | idem |
| SpO₂ / superfície | 11,22 | 5,36 | idem |
| Contorno / superfície | 4,23 | 4,16 | 3 (componente) |
| Erro / superfície | 9,58 | 6,54 | 4,5 |

## Tipografia

Roboto do sistema, com tamanhos em **sp** (acompanham a escala de fonte do Android). Os números usam algarismos tabulares (`fontFeatureSettings="tnum"`), para que valores não "pulem" de largura.

| Estilo | Base M3 | Uso |
|---|---|---|
| `TextAppearance.HealthApp.Headline` | HeadlineMedium, medium | Título "Sua saúde", onboarding |
| `.TitleLarge` | TitleLarge | Título da barra superior |
| `.Title` | TitleMedium | Título de card e de seção, pergunta do FAQ |
| `.MetricValue` | HeadlineMedium, medium, tnum | Valor nos cards do Início |
| `.MetricValueSmall` | TitleLarge, medium, tnum | Valor nos blocos de detalhe |
| `.Overline` | LabelLarge | Rótulo do indicador, cabeçalho de seção |
| `.BodyMedium` / `.Caption` / `.Small` | Body M / Body M var. / Body S var. | Texto corrido, legendas, notas |

## Espaçamento e forma

`res/values/dimens.xml`: escala 4/8 dp (`space_1`… `space_8`). A margem de tela é de 20 dp, sobe para 40 dp em ≥ 600 dp e 120 dp em ≥ 840 dp. Cards têm raio de 18 dp, padding de 16 dp e borda de 1 dp. A área de toque mínima é de 48 dp. O gráfico tem altura base de 220 dp e cresce com a fonte.

## Componentes

| Componente (briefing) | Implementação | Arquivos |
|---|---|---|
| HealthMetricCard | Card clicável: ícone no acento, rótulo, valor + unidade, legenda com período/fonte. Mostra "—" + motivo quando não há dado. | `view_metric_card.xml`, `HomeFragment.bindMetric` |
| SyncStatus | Ícone, texto com live region ("Atualizado às…", "Atualizando…", "Falha…"), botão Atualizar e barra de progresso. | `fragment_home.xml`, `HomeFragment.render` |
| PeriodSelector | `MaterialButtonToggleGroup` 7/30 dias; o período é salvo no `SavedStateHandle`. | `view_period_selector.xml`, `ui/DetailActivity.kt` |
| AccessibleChart | Gráfico (`BarChartView`/`DotChartView` sobre `ChartBase`) com eixo Y rotulado, unidade, toque para selecionar, nós virtuais para TalkBack, texto de seleção com live region e botão "Ver em lista". | `ui/ChartBase.kt`, `ui/BarChartView.kt`, `ui/DotChartView.kt`, `ui/Components.kt#setupChartListToggle` |
| EmptyState / ErrorState | Um componente para carregando, sem registros, sem permissão, indisponível e erro, sempre com ação real + "Ajuda". | `view_state.xml`, `ui/StateViews.kt` |
| FaqItem | Cabeçalho expansível (anunciado como botão, com estado expandido/recolhido). | `item_faq.xml`, `ui/Components.kt#setupExpandable` |
| SettingsItem | Linha com ícone, título, descrição e seta. | `view_list_row.xml`, `ui/Components.kt#set` |
| HealthDisclaimer | Aviso discreto no rodapé de todas as telas. | `view_disclaimer.xml` |
| ReportExportCard | Período, conteúdo, formato/destino, botão; cards de progresso e resultado. | `fragment_reports.xml` |
| Bloco de valor | Rótulo + valor + nota, lido como um único item. | `view_stat_tile.xml`, `ui/Components.kt#set` |
| Grade adaptável | Linhas de 2 colunas que viram 1 coluna quando largura ÷ fontScale < 300 dp. | `ui/Components.kt#adaptColumns` |

## Ícones

Material Icons (vetores 24 dp em `res/drawable/ic_*.xml`). O mesmo ícone sempre representa o mesmo indicador: passos `ic_steps`, coração `ic_heart`, sono `ic_sleep`, SpO₂ `ic_oxygen`. Ícones ao lado de texto são decorativos (`importantForAccessibility="no"`).

## Navegação

- Largura compacta: `BottomNavigationView` (Início, Estatísticas, Relatórios, Ajustes) com rótulos sempre visíveis.
- ≥ 600 dp: `NavigationRailView` (`layout-w600dp/activity_main.xml`).
- As abas são mantidas com show/hide para preservar a rolagem; a aba oculta não fica `RESUMED` e por isso para a atualização automática. Voltar numa aba diferente de Início leva ao Início.
- Telas de detalhe e FAQ são Activities com ← funcional e `parentActivityName`.

## Escrita

Português do Brasil, frases curtas, sem jargão: "Sem registros" (nunca "0" para ausência), "bpm", "6h 39min", datas `qua, 09/12`. Termos técnicos (SpO₂, sono efetivo) são explicados no FAQ e nas notas de cada tela.
