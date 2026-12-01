# NOTES

## Fase 1 da refatoração de prévia

- Na Rápida, o ExoPlayer usa o modo de registro tolerante do Media3 a partir do SDK 37 ou
  após a primeira falha de registro de quadros com erro 7001. A tentativa preserva a posição
  e os efeitos. Falhas identificadas num efeito desativam só esse efeito e aparecem no registro.
- Cor, camadas de ajuste e estabilização recebem o trecho e o timestamp do renderer antes do GL.
  A playlist aplica inclusões, remoções, movimentos e substituições pontuais. Um relógio do motor
  publica a posição, a fonte e o clipe para a interface.
- Para testar no aparelho, selecione **Rápida**, reproduza cortes entre trechos do mesmo arquivo
  com cores diferentes e faça seeks para os dois lados dos cortes. Repita com curvas de velocidade
  e proxies. Use o registro de desempenho para comparar com a Fase 0.

## Baseline da refatoração de prévia (0.26.0)

- **Configurações › Sobre › Compartilhar registro de erros** inclui os dados de desempenho da
  sessão, separados por modo de prévia. Seek e troca automática de clipe contam da
  descontinuidade de posição até a notificação do primeiro quadro, com janela de 5 s.
  A troca automática e os contadores do decoder são medidos na Rápida. Os percentis usam até 256 amostras
  recentes por métrica. O relatório também conta erros 7001 e normaliza o tempo de análise
  sem cache em milissegundos por minuto de vídeo.
- Para comparar builds no mesmo aparelho, encerre o processo do app antes de cada sessão.
  Use o mesmo projeto VFR e separe as sessões de original e proxy. Faça seeks curtos e
  longos, reproduza pelo menos dez cortes e analise um clipe sem cache. Compartilhe o
  registro com a revisão do build e a indicação de celular ou DeX.
- No Linux com JDK 17, `./build-local.sh check` encontrou falhas de ktlint nas fontes de teste
  Android e 37 achados do Detekt em `13ea09a` e na branch. `./build-local.sh` gerou o APK
  da branch com 274 testes do core aprovados e um ignorado.

- 2026-10-21: v0.11.1 (versionCode 17) — release debug a partir do commit do Antigravity (1da2be9): timecode SMPTE, avanço quadro a quadro, régua/snapping por quadro. APK assinado com debug key padrão. Sem repo público de releases para o Rise Edit (releases ficam neste repo).
- Build: JAVA_HOME=/home/box/jdk ANDROID_HOME=/home/box/android ./gradlew assembleDebug
- 2026-10-21: v0.12.0 (versionCode 18) — Cor LOTE A:
  - Modelo único `ColorAdjust` (core/.../ColorAdjust.kt): brilho, contraste, saturação, temperatura (`warmth`), + exposição EV, tint, sombras, realces, vibrance. JSON do clip ganha `"color": {"v":2,...}`; o array legado `"adjust"` (v1) continua sendo gravado e é migrado na leitura (`ColorAdjust.fromLegacy`). Teste: core/src/test/.../ColorAdjustTest.kt.
  - Fonte única de fórmulas: `ColorAdjustMath` (GLSL + espelho CPU). Shader próprio `color/ColorAdjustEffect.kt` (GlEffect + BaseGlShaderProgram), ordem fixa exposição→temp/tint→contraste(pivot 0.5)→sombras/realces→saturação/vibrance→LUT do grade (atlas 2D 33³, GLES2 sem textura 3D). Neutro: `isNoOp` no export; na prévia rápida passa direto (uNeutral).
  - Prévia rápida (ExoPlayer) agora usa o MESMO efeito via `setVideoEffects(ColorAdjustEffect.live)`, lendo `ColorLive` a cada quadro; redesenho pausado via `VideoFrameProcessor.REDRAW`. `FastPreviewStyle` removido. Temperatura saiu de `ClipColor` (agora só fade/opacidade).
  - UI: toque duplo no slider volta a 0 com spring (riseSpring) + háptico leve; botão "Segure para comparar" (bypass só na prévia, nunca no export).
  - Limitações: contraste/saturação não são idênticos aos efeitos Media3 antigos (Contrast/HslAdjustment) e o LUT agora vem DEPOIS dos ajustes (antes vinha antes) → projetos antigos com grade+ajuste podem mudar levemente. Sem validação em aparelho/emulador; sem prints (projeto não tem Paparazzi/Roborazzi). HDR: shader assume SDR.
- Próximos passos:
  - LOTE B: curvas (RGB/luma), HSL por faixa de cor, rodas de cor (lift/gamma/gain), keyframes de cor, histograma/waveform usando `ColorAdjustMath`.
  - LOTE C: presets do usuário (salvar/compartilhar), copiar/colar cor entre clips, ajuste em camadas/overlays, máscaras locais, HDR/log-aware, testes instrumentados de paridade prévia×export.
- 2026-10-21: v0.12.1 (versionCode 19, local, sem release) — painel Ajustar em grade (2 col. celular, até 4 em telas largas, ~170dp/col) com `designsystem/TileSlider.kt`: box arredondada com régua de ticks horizontal sob marcador central branco (versão compacta do `Wheel` de ISO do Rise Cam), valor monospace dentro, nome embaixo; arrastar horizontal muda, toque duplo zera com riseSpring + háptico. `ValueSlider` segue usado nos outros painéis. Paparazzi 1.3.5 (último estável; 2.0 ainda alpha): `./gradlew :app:recordPaparazziDebug` → app/src/test/snapshots (fora do git); prints em screenshots/0.12.1/.
- 2026-10-21: v0.13.0 (versionCode 20, local, sem release/tag/push):
  - Ajustar: "Resetar todos" (ColorAdjust.NEUTRAL) com "Desfazer" na mensagem do editor (usa o histórico/undo existente; `EditorState.messageUndo`). Abas Básico/Curvas/HSL/Rodas; "Aplicar a todos" (cor+grade em todos os clipes, desfazível).
  - Copiar/colar atributos com checklist: core `editing/ProEditing.kt` → `AttributeGroup` (básico, curvas, HSL, rodas, perfil log, curva pronta, LUT .cube, ordem LUT; orientação, estabilização, volume, fade) + `AttributeCopy` (available/close/toggle: marcar dependente marca dependência; desmarcar dependência remove dependentes). `ClipAttributes.groups` + `applyTo(clip, only)` só mexe nos grupos marcados; `resources()` lista o .cube (na colagem, .cube ausente → LUT pulado com aviso). Colar só lista o que há no clipboard; opção "Colar em todos os clipes". Testes: core/src/test/.../AttributeCopyTest.kt.
  - Filtro corrigido: `ColorAdjust.withFilter` só altera brilho/contraste/saturação/temperatura.
  - Correção de cor: log/curva/LUT em `designsystem/RiseDropdown.kt` (menu arredondado); LUT lista os .cube do projeto + "Importar .cube…"; opção "LUT antes/depois dos ajustes" (`ColorGrade.lutBeforeAdjust`, JSON `grade.lutFirst`).
  - Lote B: `ColorCurves` (master+R/G/B, monotone Fritsch–Carlson, até 12 pontos; textura 256×1 só re-enviada quando a curva muda), `HslBands` (8 faixas, peso suave ±45°, vec3 uHsl0..7), `ColorWheels` lift/gamma/gain (trackball `designsystem/ColorWheelPad.kt` + TileSlider de luminância). Tudo no mesmo shader (ColorAdjustEffect) e espelho CPU `ColorAdjustMath.apply`; medidores (histograma/waveform/zebra) agora usam ajuste+grade via `GradeLuts.applyFull`.
  - JSON: `"color".v = 3` (curves/hsl/wheels); v2 sem esses campos migra para neutro; array legado v1 continua.
  - Ficou de fora: keyframes de cor, presets do usuário, histograma/waveform sobrepostos na prévia (o painel Medidores existente já é assíncrono/reduzido). Prints: screenshots/0.13.0/.
- 2026-10-21: v0.13.1 (versionCode 21, local, sem release/tag/push) — hierarquia visual do painel de cor + design system genérico.
  - Filosofia (4 níveis, aplicar em TODOS os painéis daqui pra frente; componentes e tokens em `designsystem/Hierarchy.kt`, objeto `HierarchyTokens`):
    1. FERRAMENTAS — `SegmentedTabs`: pílula segmentada no topo, indicador deslizante (`tabSpring`, damping 0.9, quase sem bounce).
    2. AÇÕES — `ActionBar` + `PanelAction` + `PanelIconButton`: só ícone (Material Icons Extended *Rounded*: ContentCopy, ContentPaste, LibraryAdd, RestartAlt, Compare), 36dp, canto superior direito, `contentDescription` + tooltip no long-press (M3 `TooltipBox`/`PlainTooltip`). Ações `danger` (resetar) vão por último, depois de espaço + `ActionDivider`, com tint avermelhado. Não existia `PlasticIconButton` no projeto.
    3. CONTROLES DIRETOS gráficos — `GraphicSurface` (fundo #070708 mais escuro + borda sutil, raio 20) em volta do CurveEditor e de cada ColorWheelPad; canais/faixas como `ChannelChips` pequenos (com ponto de cor: R/G/B, matiz de cada faixa HSL).
    4. ESCOLHAS — `RiseDropdown` agora é campo com borda: label pequeno no topo, valor, chevron. Usado em perfil log, curva, LUT e (novo) ordem do LUT.
    Sliders seguem `TileSlider`; botões com texto só em diálogos (Selecionar todos/Desmarcar/Copiar/Colar/Cancelar).
  - Ajustar ganhou a aba "LUT/log" (reusa `GradePanel` como slot `grade` de `AdjustContent`); "Segure para comparar" virou ícone Compare na barra de ações. Resetar curva do canal = ícone dentro da superfície gráfica.
  - Prints Paparazzi: screenshots/0.13.1/ (adjustPhone, curves, hsl, wheels, lutLog, lutDropdown, copyDialog, pasteDialog, phoneDark, adjustTablet). APK: rise-edit-0.13.1-debug.apk.
  - Próximo: migrar os demais painéis (texto, áudio, velocidade…) para SegmentedTabs/ActionBar/RiseDropdown; intensidade do LUT ainda é ChoiceRow.
- 2026-10-21: v0.13.1 (publicada, tag v0.13.1) — ajustes finais antes da release:
  - Intensidade do LUT: ChoiceRow 25/50/75/100% → `TileSlider` 0..100% (toque duplo volta a 100%).
  - `SegmentedTabs(marked = …)`: ponto indicador genérico na aba com ajuste não neutro (Básico/Curvas/HSL/Rodas/LUT-log; `AdjustContent(gradeActive)`).
  - Nota "Grade: log → LUT → curva…" não aparecia: não era corte, o `Text` não tinha cor (preto sobre fundo preto). Agora `RiseMuted`.
  - Prints regenerados em screenshots/0.13.1/. Release v0.12.1/v0.13.0 nunca publicadas separadamente; notas da v0.13.1 cobrem tudo desde v0.12.0. Não testado em aparelho.
- 2026-10-21: v0.13.2 (versionCode 22, local, sem release) — bug "preview some ao mexer em cor/curvas" (S26, prévia Rápida):
  - Causa: `redrawColor` chamava `ExoPlayer.setVideoEffects(VideoFrameProcessor.REDRAW)` com o player pausado. No Media3 1.9.0 isso chega em `DefaultVideoFrameProcessor.redraw()`, que lança `UnsupportedOperationException` sem frame cache replayable — e o ExoPlayer nunca o liga (`PlaybackVideoGraphWrapper` sem `setEnableReplayableCache`). Vira PlaybackException → `PreviewEngine.failed` marcava o clip como `ImportFailed`. Confirmado lendo o fonte 1.9.0 (sem aparelho/emulador). Shader validado com glslangValidator (GLSL ES 1.00 e 3.00): OK.
  - Correção: redesenho pausado = `seekTo(índice, posição)` exato (re-decodifica o quadro pelo efeito live, que lê `ColorLive`; sliders só mudam uniforms, sem recriar pipeline).
  - Robustez: `isEffectFailure` (códigos 7xxx ou causa VFP/GL/UnsupportedOperation) → recria a prévia rápida SEM efeito (`FastPreview(colorEffect=false)`), aviso "Prévia de cor indisponível neste aparelho (código)", log Diagnostics "cor". Outros erros do player viram `MediaFault.PreviewFailed` (não "importar") com "Detalhes técnicos" expansível.
  - Export: mesmo shader estático, sem fallback silencioso; erro 5xxx do Transformer → "Não foi possível aplicar a cor na exportação (código)…".
- 2026-10-21: v0.13.3 (versionCode 23, local, sem release) — prévia pausada com cor ao vivo + layout de painel:
  - Bug S26: no modo Rápida, pausado, cor/curva só aparecia ao dar play (re-seek na mesma posição não redesenha de forma confiável). Correção: `color/PausedColorOverlay.kt` + `color/PausedColorRenderer.kt` — pausado, o quadro atual é decodificado 1x (`MediaMetadataRetriever.getScaledFrameAtTime(OPTION_CLOSEST, 1280)`, debounce 120ms) e re-colorido num contexto EGL offscreen com o MESMO shader do export: `ColorPass` (extraído de `ColorAdjustEffect`: programa, uniforms, LUT atlas 33³, textura de curvas) usado pelo efeito Media3 e pelo overlay. glReadPixels → Image sobreposto ao PlayerView (mesmos transforms). Coalescido (collectLatest, último vence) e limitado a ~30fps. Some ao dar play. `redrawColor` não faz seek quando o overlay está ativo (`ColorLive.overlayActive`); se o grab falhar, cai no seek antigo. Compare (segurar) incrementa `ColorLive.tick`.
  - Logs tag `RiseColor` (adb logcat -s RiseColor): GL ready, frame grabbed/uploaded (ms), render (ms), overlay active/hidden, redraw via overlay/seek, falhas.
  - Layout genérico (EditorWorkspace): com qualquer painel aberto a timeline (transporte+trilhas) colapsa com spring para `MiniScrubBar` (play, tempo, linha de scrub); volta ao fechar. `ToolSheetDetent` (normal 38% / expandido 60% da altura do workspace, animateDp riseSpring); alça arrasta/toca para alternar; Ajustar expande sozinho em Curvas/Rodas. CurveEditor largura total, quadrado.
  - Prints: screenshots/0.13.3/ (editorPanelNormal, editorPanelExpandedCurves, editorPanelExpandedWheels — mock do editor, Paparazzi não roda o VM). Não testado em aparelho.
- 2026-10-21: v0.13.4 (versionCode 24, local, sem release) — fechamento do painel suave + Filtros estilo CapCut:
  - Tranco ao fechar: o painel saía com `slideOutVertically` (mantém a ALTURA até o fim da animação e então é removido de uma vez), enquanto a timeline já voltava com `expandVertically` e a MiniScrubBar encolhia com outra curva. A prévia (weight 1f) era espremida e depois saltava quando o painel sumia → "tilt" da prévia (TextureView redimensionando aos saltos) + timeline com tranco. Agora timeline, MiniScrubBar e painel usam o mesmo `expandVertically/shrinkVertically(riseSpring)` + fade no mesmo spring (`layoutEnter/layoutExit` em EditorWorkspace): a altura liberada por um é tomada pelo outro no mesmo quadro, abrir/fechar simétricos.
  - `PausedColorOverlay`: o LaunchedEffect tinha `sourceMs` como key → relançava a cada quadro do play (log "overlay hidden (playing)" ~30x/s). Agora key = (uri, playing); posição vem por lambda `sourceMs: () -> Long` lida em `snapshotFlow.distinctUntilChanged` só quando pausado. Mantém a imagem anterior até o novo quadro (sem piscar).
  - Filtros: core `color/FilterPresets.kt` (`FilterPreset(id,name,adjust,category)`, `FilterRegistry.all/register/match` com intensidade; "Nenhum" sempre primeiro). UI `tools/FiltersPanel.kt`: chips de categoria (ChannelChips), carrossel LazyRow de boxes 72dp com miniatura (quadro atual a 160px, `PausedColorRenderer.thumbnails` = mesmo ColorPass, texturas próprias; LruCache), nome embaixo, borda branca + check; TileSlider de intensidade 0–100% (toque duplo → 100%). Fallback: amostra procedural colorida pelo espelho CPU `ColorAdjustMath`. Filtro continua só mexendo em brilho/contraste/saturação/temperatura. Teste: FilterRegistryTest.
  - Prints: screenshots/0.13.4/ (filtersNone, filtersSelected, filtersCustom; miniaturas = amostra CPU). Não testado em aparelho.
  - Pendente: PreviewPanel ainda lê state.positionMs/previewSourceMs no topo (fade/gain/estabilização dependem da posição) → recompõe por quadro durante o play; mover para graphicsLayer lambdas exige passar a posição como State.
- 2026-10-21: v0.14.0 (versionCode 25, local, sem release/push) — scopes, keyframes de cor, presets do usuário, export .cube:
  - Keyframes de cor: core `color/ColorKeyframes.kt` — `ColorKeyGroup` (basic/curves/hsl/wheels/lut = uma aba do Ajustar cada), `ColorKey(timeMs SOURCE, adjust, lutIntensity)`, `Clip.colorKeys` + `Clip.colorAt(sourceMs)` (fonte única: prévia, overlay pausado, medidores, scopes e export). Interpolação smoothstep entre keys (C1); curvas interpolam ponto a ponto se mesmo nº de pontos, senão step; HSL/rodas/básicos lerp; intensidade do LUT quantizada em 0.02 (atlas 33³ cacheado por passo em `GradeLuts.cube`, sem re-bake por quadro). `ColorKeyEdits`: auto-key (mexer num grupo com keys grava key no cursor; base `adjustments` recebe o valor), toggle do diamante (remover a última key "assa" o valor na base). JSON do clip: `"colorKeys": {"v":1,"tracks":{grupo:[{t,color(v3),lut}]}}`; ausente = sem animação (projetos ≤0.13.x); grupos desconhecidos ignorados. Testes: ColorKeyframesTest.
  - Shader: `ColorAdjustEffect(clip, offsetMs, preview)` lê `clip.colorAt(clip.sourceAt(ptUs/1000 − offset))` por quadro (mesmo mapeamento do ClipTransform) → só uniforms; textura de curvas continua re-enviada só quando muda. Prévia rápida (ExoPlayer): o efeito live lê `ColorLive.current()` = `keys.colorAt(ColorLive.sourceMs)`, com sourceMs atualizado pelo PreviewPanel a cada quadro (NÃO usa o presentationTimeUs do ExoPlayer, que carrega offset de renderer). Pausado: overlay recebe o valor no tempo atual.
  - UI: diamante (vetor próprio `KeyDiamond`, losango arredondado no grid 24dp — não há losango de keyframe nos Material Symbols; `Diamond` é uma gema) no início da linha de ações do Ajustar, por aba: dourado = key no cursor, branco = grupo animado, apagado = sem keys; ‹ › pulam para key anterior/próxima. Marcas douradas na MiniScrubBar (`marks`) e nas marcas de key do clip na timeline (TimelineLayout).
  - Scopes: `color/ScopesOverlay.kt` (`Scopes` estado app-wide, `ScopesBox` stateless) no canto superior direito da prévia, translúcido, chips Luma/RGB/Vetor/Hist, alça (OpenInFull) redimensiona 128–300dp. Core `Meters.parade/vectorscope/histogramRgb/chroma/SKIN_LINE_RAD` (linha de pele derivada de rgb de referência, ≈123°). Fonte: pausado = bitmap do `PausedColorRenderer` (ColorPass, `ColorLive.scopeFrame`); tocando ou sem overlay = quadro 192px via MediaMetadataRetriever + espelho CPU em `colorAt`, assíncrono, ~10fps máx. Toggle = ícone Insights na ActionBar do Ajustar. Painel Medidores segue existindo (agora usa `colorAt`).
  - Presets do usuário: core `color/UserPresets.kt` (`UserPreset` com grupos; só grava os grupos escolhidos). `tools/ColorExtras.kt`: `UserPresetStore` (filesDir/user_presets.json, `{"v":1,"presets":[...]}`, escrita atômica via .tmp), `SavePresetDialog` (checklist com `AttributeCopy`/`AttributeGroup.COLOR_*`), `ManagePresetDialog` (long-press: renomear/excluir). Filtros ganha categoria "Meus" (id `user:…`) com miniatura pelo mesmo ColorPass; aplicar só mexe nos grupos do preset; sem slider de intensidade. Ação BookmarkAdd no Ajustar.
  - Export .cube: core `color/CubeExport.kt` (# comentário, TITLE, LUT_3D_SIZE, DOMAIN_MIN/MAX, R mais rápido, %.6f). App `gradeTransform` = espelho CPU (LUT antes/depois + ColorAdjustMath) no valor do cursor; 33³ (padrão) ou 65³; aviso se o clipe tem keyframes; SAF `CreateDocument`. Ação FileDownload. Teste: CubeExportTest (formato, ida e volta pelo parser, igual ao espelho CPU).
  - "Resetar todos" também limpa keys de cor (exceto LUT). Copiar/colar e "Aplicar a todos" NÃO levam keyframes.
  - Prints: screenshots/0.14.0/ (scopesWaveform/Parade/Vectorscope/Histogram, keyframesBasicTab, keyframesCurvesTab, savePreset, filtersMine, exportCube). APK: rise-edit-0.14.0-debug.apk. Não testado em aparelho.
  - Pendente/risco: linha de ações do Ajustar passou a ter até 8 ícones + diamante → rola horizontalmente no celular (copiar/colar/resetar ficam fora da tela até rolar); considerar menu "mais". Scopes tocando dependem do MediaMetadataRetriever (pode ficar < 10fps em 4K/HEVC).
- 2026-10-21: v0.15.0 (versionCode 26) — barra de ações com menu "mais", Combinar cor, Qualifier, Vinheta:
  - `designsystem/Hierarchy.kt`: `PanelAction(primary=…)` + `ActionOverflow.split` (puro, testado em LocalColorShots.overflowSplit) + `ActionBar(extraSlots)`: se tudo cabe, mostra tudo; senão ficam só as primárias + botão MoreHoriz ("Mais ações") com `ActionMenuItems` (ícone+nome, destrutivas por último em vermelho após divisor). Ajustar: visível = diamante, comparar, scopes; menu = copiar, colar, aplicar a todos, combinar cor, salvar preset, exportar .cube, resetar. `SegmentedTabs(minTab=76dp)` rola horizontalmente (centraliza a aba) quando não cabe — Ajustar agora tem 7 abas.
  - Combinar cor: core `color/ColorMatch.kt` (`FrameStats` YCbCr BT.709: média/desvio Y/Cb/Cr, percentis 2/50/98 de Y, croma médio; `ColorMatch.solve` = Gauss–Newton amortecido (Levenberg) sobre o espelho CPU `ColorAdjustMath.apply`, resolve exposição/contraste/temperatura/tint/saturação; `blend` = intensidade). Só campos básicos mudam (curvas/HSL/rodas/qualifier/vinheta preservados). App `tools/ColorMatchPanel.kt`: diálogo com miniaturas (referência = renderizada com a cor dela via GradeLuts.applyFull; alvos marcáveis, atual pré-marcado), TileSlider de intensidade, aplica via `ProjectCommands.applyColorMatch` (desfazível; clipes com keys ganham key no tempo amostrado). Amostra: cursor para o clipe selecionado, meio do clipe para os outros, 64px. Log RiseColor "match …" com distância antes/depois. Testes: ColorMatchTest.
  - Qualifier (aba "Seleção"): core `color/LocalColor.kt` `Qualifier` (hue centro/largura/suavidade, sat mín/máx/suav., lum mín/máx/suav.; ajustes matiz ±60°, saturação, luminosidade, exposição, temperatura). Chave sobre a cor de ENTRADA do estágio de ajuste (após LUT-antes, se houver), aplicada depois das curvas e antes do LUT-depois. Conta-gotas: `ColorTools.eyedropper` reaproveita o pick da prévia (`FrameSampler`, quadro original) → `Qualifier.pick`. "Ver máscara" = `ColorLive.showMask` → uniform `uQMask` (só prévia; nunca export). Keyframeável (`ColorKeyGroup.QUALIFIER`, matiz interpola pelo caminho curto), copiável (`AttributeGroup.COLOR_QUALIFIER`), presets.
  - Vinheta: `Vignette` (quantidade −1..1 [negativo escurece], tamanho, suavidade, arredondamento −1..1 [1 círculo, 0 elipse do quadro, −1 retângulo arredondado via superelipse], centro cx/cy y-para-baixo). Último passo do shader (após LUT). `uAspect` vem de `configure()` no efeito Media3 e de width/height no renderer pausado; `uFlipY` corrige a origem do bitmap no overlay pausado. Centro arrastável: `VignetteHandle` sobre a prévia (coords do quadro de vídeo) enquanto a aba está aberta. Grupo de key `VIGNETTE`, `AttributeGroup.COLOR_VIGNETTE`.
  - Shader: `LocalColorMath.GLSL` (+ espelho CPU `LocalColorMath`) concatenado ao `ColorAdjustMath.GLSL`; novo `uAmount` (mix original→resultado; base da opacidade da camada de ajuste). Validado com glslangValidator (ES 1.00 e 3.00).
  - JSON: `"color".v = 4` com `qualifier`/`vignette`; v3 migra para neutro. Presets sem lista de grupos (≤0.14) = 4 grupos antigos. `ColorAdjust.isNeutral` trata qualifier sem ajustes como neutro; `isGlobalNeutral` controla `uNeutral`.
  - Prints: screenshots/0.15.0/. Não testado em aparelho.

## 0.16.0 (versionCode 27) — Camada de ajuste
- `core/AdjustmentLayer.kt`: AdjustmentLayer (trilha própria, início/duração/trim, opacidade, cor completa com keyframes em tempo local) + AdjustmentStack (ordem trilha→início, aplicação de baixo→cima). Base `MaskTarget` para máscaras em 0.17 (não implementadas).
- JSON schema 9 (`adjustmentLayers`); schemas 1..8 migram sem camadas. Testes: AdjustmentLayerTest.
- Export: `Composition.Builder.setEffects` (pós-composição). Preview Rápida: efeito live lendo `ColorLive.layers`; pausado/Fiel: passes extras via FBO ping-pong.
- UI: faixa "Ajuste" (lane 7), botão '+' e menus "Camada de ajuste"; painel de cor com cabeçalho de camada + opacidade; copiar/colar entre camadas e clipes.
- Riscos: TODO do Media3 1.9 sobre efeitos de composição; na Rápida a camada é aplicada ao frame do clipe (vinheta pode diferir com corte de aspecto); não testado em aparelho.
- Pré-existente: `./build-local.sh check` falha em ktlint/detekt/lint (ExportService UnstableApi, FiltersPanel produceState) — fora do escopo.
- Release: https://github.com/Marcelov07br/rise-edit/releases/tag/v0.16.0 (commit 015b292, tag v0.16.0, APK debug anexado).

## 0.17.0 (versionCode 28, local, sem release) — Máscaras (ferramenta própria)
- Core `core/mask/Mask.kt`: `MaskType` (retângulo c/ cantos, elipse, gradiente linear, gradiente radial, cor = chave do qualifier), `MaskGeom` (cx/cy y-para-baixo, w/h em fração do quadro, rotação °, feather), `Mask` (inverter, opacidade, op somar/subtrair/intersecção, ligado, keys), `MaskSet` (até 4; a 1ª sempre inicia a união; combinação sequencial), `MaskMath` = fonte única: CPU `coverage` + `GLSL` (`maskCoverage(uv, aspect, key)`, uniforms uMkA/B/C/QH/QS/QL0..3 + uMkN, sem arrays GLSL). `LocalColorMath.qualMaskP` parametrizado (qualMask continua igual).
- Alvos: `Clip.masks` (clip principal: cor do take só dentro; clip de `VideoOverlay`: vira alpha), `AdjustmentLayer.masks` (MaskTarget agora expõe `masks`). Keys em tempo de fonte (clip/overlay) ou local (camada); trim da camada desloca as keys.
- Avaliação: `Clip.colorAt`/`AdjustmentLayer.colorAt` anexam as máscaras avaliadas em `ColorAdjust.masks` (campo transitório, não serializado, ignorado em isNeutral) → prévia Rápida (efeito live), pausado (ColorPass offscreen), Fiel e export recebem as mesmas máscaras pelo mesmo caminho. `ColorPass`: `mix(orig, cor, uAmount × cobertura)`; camada de ajuste = mistura ajustado×original pela máscara. Overlay: `OverlayLookEffect` multiplica o alpha pela cobertura (tempo = presentationTime − offset → fonte); na Rápida o overlay usa bitmap 96px do espelho CPU com DstIn (máscara por cor só exata no Fiel/export). Shaders validados com glslangValidator (ES 1.00/3.00).
- "Ver máscara": `ColorLive.maskViewClip` / `maskViewLayer` (só prévia) → cobertura em cinza.
- UI: botão "Máscara" (EditorTool.Masks, ícone FilterCenterFocus) nas barras de Clipe, Overlay e Camada de ajuste (fora do menu Cor). A antiga máscara simples do overlay virou "Forma". Painel `tools/MaskPanel.kt` (stateless `MaskContent`): cabeçalho alvo + diamante de key + ActionBar (ver máscara, copiar, colar, excluir), chips "+ tipo", lista combinada (op cíclico, inverter, ligar/desligar), controles TileSlider (posição, tamanho, rotação, suavidade, cantos, opacidade; cor: matiz/faixa/sat/lum + conta-gotas). `tools/MaskHandles.kt`: contorno de todas as máscaras + alças da selecionada (mover no corpo, canto = tamanho, knob superior = girar com snap 45° e háptico, knob dourado = feather), spring 0.8 de damping no knob ativo, háptico leve ao pegar/selecionar. Mexer com keys grava key no cursor (auto-key).
- Copiar/colar: `AttributeGroup.MASKS` no checklist seletivo (com keys, ids novos) + copiar/colar direto no painel (qualquer alvo, inclusive overlay; soma até 4).
- JSON: projeto schema 10; clip/camada ganham `"masks": {"v":1,"masks":[…]}`; ausente (≤ 9) = sem máscara; tipos desconhecidos ignorados; >4 cortado. Testes: core/src/test/.../mask/MaskTest.kt (geometria, aspect/rotação, feather, gradientes, cor, combinação, cap, keys, colorAt, camada, JSON/migração, copiar/colar, uniforms × GLSL).
- Logs: `adb logcat -s RiseMask RiseColor` (add/remove/key/paste/grab/ver máscara/conta-gotas).
- Prints: screenshots/0.17.0/ (maskTool, maskEmpty, handlesOnPreview, combinedList, colorMask, maskView, overlayTarget). APK: rise-edit-0.17.0-debug.apk.

### Revisão final da cor (0.13–0.17) — FASE DE COR CONCLUÍDA
- Lint: ExportService (opt-in UnstableApi no arquivo) e FiltersPanel (produceState → remember+LaunchedEffect) corrigidos; `:app:lintDebug` passa.
- ktlint: arquivos de cor formatados (ktlintFormat) e linhas longas quebradas à mão; `UserPresets.kt` → `UserPreset.kt`. detekt: `ColorPass.draw` dividido (setGrade/setGlobal/setLocal/setMasks), `PausedColorRenderer.attach`, máscaras divididas; funções de UI/dispatch planas de cor com `@Suppress` + comentário do motivo.
- Pendências conhecidas (fora da cor): detekt LongMethod em EditorWorkspace, ExportService.onStartCommand, TimelineLayout.timelineEntries; ktlint em arquivos não-cor (EditorMessage, EditorScreen, ValueSlider, PreviewPanel wildcard imports, MediaFault…) — pré-existentes, `./build-local.sh check` ainda falha só por eles.
- Pendências da cor/máscaras: tracking automático; alças do overlay seguem a caixa do overlay mas não o recorte "Forma"; na Rápida a camada de ajuste roda sobre o quadro do clipe (máscara/vinheta podem deslocar com corte de aspecto, como na 0.16); máscara por cor em overlay só no Fiel/export; ~26 vec uniforms a mais no fragment shader (ok em GPUs atuais, limite GLES2 mínimo é 16); HDR/log-aware e paridade instrumentada prévia×export continuam pendentes; nada testado em aparelho.
- 2026-10-21: v0.18.0 (versionCode 29, local, sem release/tag/push) — CORTE:
  - Painel "Corte" (`tools/TrimPanel.kt`, stateless `CutPanel`/`CutActions`/`cutActionList`): `ActionBar` só ícones (Dividir e Duplicar à vista; menu "mais": cortar início até o cursor, cortar do cursor ao fim, mover ←/→, ripple ligado/desligado; resetar a aba e excluir em vermelho) + `SegmentedTabs` Corte | Velocidade | Fade. A ferramenta "Velocidade" abre a mesma tela na aba Velocidade (`SpeedPanel`).
  - Aba Corte: `TrimStrip` em `GraphicSurface`, tira de miniaturas da fonte inteira (`MediaAssets.thumbnail`, proxy quando houver), fora do trecho escurecido, alças brancas de 32dp de toque, snap no cursor com háptico leve, mola riseSpring ao pegar; aplica ao soltar (sem "Aplicar"). Timecode mono + ±1 quadro por borda (`FrameGrid(export.fps)`, passo escala com a velocidade). Overlay usa a mesma tira (`OverlayTrimPanel`).
  - Velocidade: `TileSlider` contínuo 0,1–10× em escala log (centro = 1×, toque duplo volta a 1×), predefinições num `RiseDropdown`, `RiseDropdown` "Tom do áudio" (Manter tom / Acompanhar). `SpeedPoint` aceita 0.1..10 (antes 0.25..4). Sem curvas (fora do escopo). `Clip.keepPitch` (JSON `"keepPitch"`, ausente = true; schema continua 10). Prévia: `PlaybackParameters(speed, pitch)` limitado a 8× (limite do Sonic do ExoPlayer); export: `SonicAudioProcessor.setPitch(speed)` quando tom livre (só velocidade constante).
  - Fade: `TileSlider` de duração (0 até metade do clipe, máx 3 s) + `RiseDropdown` de durações rápidas (único tipo continua fade preto).
  - Core: `core/editing/ClipEdits.kt` — `duplicate` (id novo, `masks.withNewIds()`, áudio separado duplicado com id novo e ligado à cópia, `syncAll`), `cutToCursor` (usa `sourceAt`, mín 40 ms), `nudge`, `speed`. Comandos em `editor/CutCommands.kt` (ProjectCommands ficou grande demais pro detekt); todos via `document.edit` → 1 passo de undo. Teste: core/src/test/.../editing/ClipEditsTest.kt (inclui undo/redo via HistoryController).
  - Timeline: botão flutuante "Dividir" (`SplitAtCursorButton`) no cursor quando o clipe principal sob ele está selecionado (scaleIn/out riseSpring + háptico); alças 16dp e raio de toque 24dp (antes 14/22); ícone de ripple no cabeçalho. `vm.rippleMode` (só na sessão) faz "Excluir" do painel usar `rippleDelete`.
  - Logs: `adb logcat -s RiseCut`.
  - Prints (Paparazzi, `CutShots`): screenshots/0.18.0/ (cutPanelTabs, speedTab, fadeTab, trimStrip, moreMenu, timelineSplitButton — este é uma timeline simulada com o botão real, porque o TimelineStage precisa do ViewModel). APK: rise-edit-0.18.0-debug.apk.
  - Fora/pendente: congelar quadro (precisa de clipe de imagem, que não existe; ExoPlayer não desenha imagem na superfície da prévia), substituir mídia, reverso e curvas de velocidade; lupa de tempo ao arrastar na timeline; a duplicação não desloca textos/overlays (ficam no tempo absoluto); áudio separado não acompanha a velocidade (igual antes); prévia acima de 8× toca a 8×; nada testado em aparelho.
- 2026-10-21: v0.18.1 (versionCode 30, local, sem release/tag/push) — correções do teste no S26:
  - ÁUDIO: causa raiz = a prévia Rápida (padrão e fallback da Fiel) só montava um ExoPlayer com os clipes da faixa principal; itens da faixa de áudio (música importada, áudio separado) nunca eram montados, e o clipe separado fica `muted` → silêncio. Agora `preview/FastAudioLayers.kt` cria um ExoPlayer só de áudio por item audível (até 6), recortado em start..end, seguindo a agulha do principal a cada tick (seek se drift > 120 ms, play/pause junto, ganho = volume × fade, mudo global respeitado). Regra pura em `core/timeline/AudioSchedule.kt` (mesma do export: offset, corte no fim do projeto, envelope) + AudioScheduleTest. Export/Fiel já incluíam as faixas (`buildAudioSequences`, sequência com trackTypes=AUDIO, o que satisfaz a regra do Media3 para gap inicial). Logs: `adb logcat -s RiseAudio` (faixas montadas, itens fora, erro por faixa, sequências da composição).
  - DIVIDIR: regra única em `core/editing/SplitAtPlayhead.kt` (+ teste): camada selecionada (áudio/overlay/texto/ajuste) → só ela; senão → clipe principal sob a agulha; desabilitado a < 1 quadro (export.fps) da borda; seleciona a parte da direita (ids novos, máscaras novas; keys de texto/overlay/ajuste deslocadas para a metade direita parecer igual; metade direita de áudio separado vira item livre). Botão "Dividir" (ícone + rótulo) é o 1º item de toda barra da timeline (`EditorMenus.toolbarLevel`); o botão flutuante da 0.18.0 saiu (um só ponto). Comando em `CutCommands.split`.
  - MINIATURAS: causa raiz = `ClipBackground` desenhava sempre 3 miniaturas esticadas (weight) na parte visível do clipe, e frames por keyframe (CLOSEST_SYNC). Agora `core/timeline/FilmStrip.kt` (+ teste): tile k = quadro do tempo de fonte k·passo, passo fixo por zoom (40 ms…5 min, ~40dp), x pela saída real (velocidade incluída), cortado na borda, só tiles visíveis, `key(sourceMs)`; no trim revela/esconde tiles reais. `MediaAssets.thumbnail` usa OPTION_CLOSEST e cache de 96.
  - Prints: screenshots/0.18.1/ (toolbarSplit, timelineFilmStrip — esta usa o mesmo cálculo do ClipBackground com quadros falsos). APK: rise-edit-0.18.1-debug.apk.
  - Riscos: N players de áudio na prévia Rápida (decoders/memória; sincronia ~120 ms, sem sample-accurate); J/L-cut (lead/tail) seguem ignorados na mixagem (igual ao export); OPTION_CLOSEST é mais lento em fontes 4K sem proxy; MediaAssets segue com ktlint/detekt pré-existentes (não reformatado).
- 2026-10-21: v0.19.0 (versionCode 31, commit local sobre b0dc530, sem push/release):
  - Configurações virou rota própria (`settings/SettingsRoute.kt` + `SettingsScreen.kt`), persistida em DataStore (`SettingsStore`, `AppSettings.toMap/fromMap`). Removidos login/token e busca automática de update (UpdateManager/UpdateViewModel/SettingsPanel apagados; permissão REQUEST_INSTALL_PACKAGES fora). Atualizações = só a versão instalada (sem link externo).
  - Seções ligadas a comportamento real: tema Escuro/Claro/Sistema (`RisePalette` snapshot-state), acento fixo, háptico (LocalHapticFeedback no-op), reduzir animações (spring rápido sem bounce); projeto padrão (proporção/resolução/NTSC-PAL/fps/duração da foto); export (codec, qualidade, pasta SAF fixa → `createInTree`); prévia padrão, proxy 4K auto, limpar cache (mantém proxies em uso); timeline (ímã, ripple, densidade de miniaturas); sobre (versão, registro de erros, licenças).
  - Ocultos de propósito: autosave (edição já salva na hora) e HDR/10-bit (shaders GL assumem SDR; export faz tone-map).
  - Criar projeto (`NewProjectScreen`): nome, proporção 16:9/9:16/1:1/4:5/4:3/21:9, 720p–4K, NTSC (23,976/24/29,97/30/59,94/60) ou PAL (25/50/24). `ExportSettings.ntsc` → fps real 1000/1001 no FrameDropEffect e no passo de quadro. Timecode segue nominal (sem drop-frame).
  - Seletor próprio (`picker/`): MediaStore, abas Vídeos|Imagens, grade 3 col., duração, ordem de toque, Adicionar. Permissões READ_MEDIA_VIDEO/IMAGES, VISUAL_USER_SELECTED (acesso parcial com "Escolher mais"), READ_EXTERNAL_STORAGE ≤32. Fotos viram MP4 H.264 + AAC mudo (`media/StillClip`, ≤1920 px, 30 fps) em filesDir/stills, duração das Configurações.
  - Testes: settings/SettingsLogicTest, core ProjectFormatTest. Prints: screenshots/0.19.0.
  - Correções pré-publicação (mesma 0.19.0/31): insets centralizados em `designsystem/SafeArea.kt` (`riseSafeArea()` = safeDrawing: status, navegação/gestos, recorte, IME; consumido, então aninhar não duplica; `RiseScreenFrame` = fundo edge-to-edge + conteúdo seguro). Aplicado na raiz do MainActivity (todas as rotas), seletor (Dialog sem decorFits), tela cheia da prévia e folha de texto; ícones da barra seguem o tema do app. `LocalRiseInsets` permite simular barras no Paparazzi → screenshots/0.19.0-insets. Privacidade: removido link/menção ao repositório do app (Atualizações mostra só a versão; `UpdatePolicy` apagado).
- 2026-10-21: v0.19.1 (versionCode 32, commit local, sem release) — correções do teste no S26:
  - Seletor de mídia deixou de ser Dialog: é um overlay dentro da janela (BackHandler + bloqueio de toques), então a área segura da activity vale e "Adicionar" fica acima da barra de gestos; grade com contentPadding inferior. Criar projeto/Configurações rolam dentro de `riseSafeArea()`; painéis do editor já ficam dentro da raiz segura.
  - Tema claro removido por completo (ThemeMode, tokens claros, Sistema/Claro, barra clara). Tokens voltaram às constantes AMOLED da 0.18.1; só a cor de destaque é escolhível (`RisePalette.accent`). Ícones das barras sempre claros.
  - Causa do baixo contraste na home: a raiz trocou `Surface` por Box (0.19.0) e o texto sem cor explícita caiu no LocalContentColor padrão (preto). `RiseTheme` agora provê LocalContentColor = branco.
  - HomeScreen aceita `library = null` (prints). Prints: screenshots/0.19.1 (home, seletor c/ barra de gestos, Aparência, editor).
- 2026-10-21: v0.19.2 (versionCode 33, commit local, sem release) — prévia Fiel congelando (Xiaomi 17 Ultra, ROM custom; 7001 · NoSuchElementException: null):
  - Causa provável (HIPÓTESE, não confirmada sem stack do aparelho): nosso código não tem first()/last()/maxOf em lista vazia no caminho do Fiel (auditado; `sizes.first()` do compositor virou firstOrNull por segurança). `NoSuchElementException` com mensagem null é a assinatura de `Queue.element()/remove()` vazios; no Media3 1.9 o candidato é `ExternalTextureManager.maybeQueueFrameToExternalShaderProgram` (pendingFrames vazio quando a SurfaceTexture entrega um quadro que o player não registrou). Isso explica 1º quadro e congelamento.
  - `media/FrameCompat`: após a 1ª falha com essa assinatura, ativa (e lembra por aparelho) `DefaultVideoFrameProcessor.Factory.Builder().setRequireRegisteringAllInputFrames(false)` e recria o Fiel; se falhar de novo, cai para a Rápida mantendo a agulha, com aviso. Export (Transformer) repete uma vez no mesmo modo; proxy e fotos usam o modo se ativo. Senão, erro claro pedindo o registro.
  - `diagnostics/ColorDiagnostics` (tag RiseColor): stack completo + causa raiz, fabricante/marca/modelo/SoC/SDK/fingerprint, por clipe mime/perfil/nível/cor/bitdepth e decodificadores do MediaCodecList (com fallback para listas vazias). Salvo em error-*.txt e incluído no "Compartilhar registro de erros".
- 2026-10-21: v0.19.3 (versionCode 34, commit local, sem release) — scrub ao vivo na Rápida + dado do S26:
  - Causa do "arrasto não atualiza" (achada no código): o `PausedColorOverlay` continuava visível durante o arrasto com o quadro antigo (só sumia no play), e o grab OPTION_CLOSEST em 4K/10-bit era cancelado a cada movimento; cada seek EXACT ainda decodificava desde o keyframe, acumulando seeks.
  - `preview/ScrubSeeker` (testado): 1 seek em voo, o próximo usa a última posição; libera em `onRenderedFirstFrame` ou após 400 ms. No arrasto: `setScrubbingModeEnabled(true)` + `ScrubbingModeParameters` (API real do Media3 1.9: áudio desligado, `setShouldIncreaseCodecOperatingRate`) + `SeekParameters.CLOSEST_SYNC`; ao soltar: EXACT na posição final e o overlay de cor re-captura. Overlay oculto no arrasto; enquanto o seek não chega, a miniatura mais próxima já em cache (`MediaAssets.nearestCached`, sem decodificar) cobre a prévia. A Rápida já usa o proxy quando existe.
  - Registro 0.19.1 do S26 (SM-S948B, Android 17/SDK 37): 7001/NoSuchElement com H.264 comum 8-bit SDR 1080x1920 a 29,567234 fps (VFR), na Fiel e na Rápida com cor. Reforça a hipótese da fila de quadros registrados (quadros extras/decode-only na SurfaceTexture), possivelmente comportamento do Android 17. Nada nosso depende de fps inteiro na prévia (FrameDropEffect só no export). A Rápida usa o VideoSink padrão do ExoPlayer (modo tolerante exigiria RenderersFactory próprio) → lá o fallback segue sendo desligar a cor.
  - ColorDiagnostics registra o fps fracionário (antes truncava) e marca "VFR provável".
- 2026-10-23: v0.20.0 (versionCode 35, branch local `glm-stab`, sem push/release) — PR #6 (GLM, base 0.19.0) aplicado por cherry-pick sobre 0.19.3 e revisado.
  - O PR: `StabilizeMethod` RIGID/WARP + `rollingShutter` (JSON `method`/`rs`, opcionais), `Correction.velocity` (diferença central capada em 5%/amostra) e zoom extra para o alcance do warp; `StabilizationEffect` virou um GlProgram próprio (rígido + cisalhamento por linha) e passou a rodar também na prévia Rápida (`StabilizationEffect.live` lendo `StabilizationLive`, sem rebuild); o overlay pausado só é usado quando não é WARP; painel com SegmentedTabs Estabilidade/Distorção/Análise + TileSlider. Testes MotionSmoothingTest.
  - Corrigido: shader aplicava a matriz direta ao amostrar (correção invertida) → agora inversa; amostragem com y-up `vec2(outUv.x, 1-outUv.y)` (antes invertia verticalmente); fora de [0,1] = preto (sem bordas esticadas); instância live derivava o tempo da UI → agora `clipStartMs + presentationTimeUs/1000` (Media3 1.9.0: ExoPlayer ajusta buffers por `-startPositionUs` no MediaCodecVideoRenderer, i.e. tempo relativo ao item clipado); `comparing` só afeta a live (export/Fiel nunca); staticResolver mantido em tempo de composição (CompositionPlayer: `offsetToCompositionTimeUs` em SequenceRenderersFactory; Transformer: `totalDurationUs` em SequenceAssetLoader). Painel: erro de sintaxe (linha colada), `ChoiceRow`/`FilterChip` → `RiseDropdown`/`RiseToggle`, `"%d%%".format(Float)` (crash IllegalFormatConversion) → roundToInt; conteúdo stateless `StabilizeContent(state, StabilizeActions)` para Paparazzi. Conflitos (PreviewPanel miniatura de scrub, FastPreview scrubbing mode) resolvidos mantendo 0.19.3.
  - Não verificado em aparelho: sinal/escala do warp (uWarp) e a sensação na prévia ao vivo. Prints: screenshots/0.20.0/stabilize-*.png (StabilizeShots).
  - Painel de estabilização alinhado ao de cor: ActionBar no canto superior direito (ligar/desligar `PowerSettingsNew`, antes/depois, copiar, colar | resetar em vermelho separado); switch "Ativada" removido; presets em RiseDropdown; Crop só na Estabilidade; Distorção = Método + ícone de info (bolha curta em GraphicSurface, sem parágrafo) + dials Distorção/"Força do Warp"; Análise = GraphicSurface com gráfico X medido vs suavizado (`motionPaths`: amostra + correção do MotionSmoother), estado vazio "Sem análise" e botão Analisar. Prints regenerados em screenshots/0.20.0/. Release v0.20.0 publicado (main + tag).
- 2026-10-23: v0.21.0 (versionCode 36, branch local `v0.21.0`, sem push/release).
  - Erro 7001 (NoSuchElementException, prévia Fiel; S26 Android 17 e ROM Xiaomi, H.264 1080x1920 VFR). Hipótese (Media3 1.9.0): `ExternalTextureManager.maybeQueueFrameToExternalShaderProgram` chama `pendingFrames.element()`. Quando a SurfaceTexture entrega um quadro que não foi registrado (quadro extra ou adiantado), a fila está vazia e sai um NoSuchElementException sem mensagem, igual ao relatado. Os `.first()`/`.last()` dos nossos efeitos estão protegidos e as exceções do Kotlin têm mensagem. Correção: `FrameCompat.proactive(sdk >= 37)` liga de saída o modo tolerante (`setRequireRegisteringAllInputFrames(false)`, que re-registra `lastRegisteredFrame` a cada callback, então a fila não esvazia). O aprendizado e o fallback por aparelho continuam valendo para a ROM Xiaomi. Não verificado em aparelho.
  - Cor na prévia Rápida: não foi ativada. O ExoPlayer `setVideoEffects` usa um DefaultVideoFrameProcessor padrão; deixá-lo tolerante exigiria um RenderersFactory próprio (MediaCodecVideoRenderer.Builder.setVideoSink → PlaybackVideoGraphWrapper.Builder.setVideoGraphFactory), o que é arriscado. Mantido o fallback atual.
  - Corte (TrimPanel), novas ações no ActionBar/menu "mais":
    - Congelar quadro: MediaMetadataRetriever OPTION_CLOSEST → PNG → StillClip de 10 s, inserido com 2 s (dá para estender com as alças). Divide na agulha.
    - Substituir mídia: picker do app. `MediaReplace.replace` mantém id, efeitos, cor, keys, máscaras, velocidade e duração; o ponto de entrada é mantido se couber. A estabilização é desligada porque a análise era da mídia antiga.
    - Inverter: o Transformer 1.9.0 não tem API de reverso. Os quadros do trecho são lidos de trás para frente (MMR, 25 fps, lado maior 1280) e viram uma sequência de imagens no Transformer, com AAC mudo. Só vídeo, trecho de até 20 s.
    - Lupa de tempo: ao segurar uma alça, aparecem uma régua de ±1,5 s com um tick por quadro, a miniatura e o timecode/quadro.
  - Aba "Curva": GraphicSurface com 5 pontos arrastáveis (escala log de 0,1× a 10×, interpolação suave) e predefinições Constante/Montagem/Herói/Bullet/Rampa ↑/↓. A curva vira passos de 100 ms em `speedPoints`, então a Fiel e a exportação usam o SpeedProvider oficial (ClipSpeed) e a Rápida segue `speedAt` por tick (até 8×). Testes em CutToolsTest.
  - 4:2:2/10 bits: a importação já falhava com uma mensagem tipada. Agora `UnsupportedChroma(chroma, bits, codec)` nomeia o formato ("vídeo H.264 4:2:2 · 10 bits") quando o MediaCodecList não tem decodificador.
  - Pesquisa decoder_ffmpeg 1.9.0: `ExperimentalFfmpegVideoRenderer` é um stub ("not yet functional", supportsFormat → UNSUPPORTED); só o áudio funciona. Não está no Maven: é preciso compilar FFmpeg 6.0 com NDK (build_ffmpeg.sh). Recomendação: na importação, decodificar com FFmpeg nativo (h264/hevc) para um proxy 4:2:0 encodado com MediaCodec.
  - Não verificado em aparelho: orientação dos quadros do MMR (congelar/inverter em vídeo girado), tempo de inversão e uso de disco. Prints: screenshots/0.21.0/.

## 0.21.0 — conversão 10-bit 4:2:2 na importação (FFmpeg LGPL)
- `tools/ffmpeg/build.sh`: FFmpeg 7.1.1 oficial (SHA256 verificado), NDK 27.2, arm64-v8a, API 27, só LGPL
  (sem --enable-gpl/nonfree, --disable-autodetect). Só decoders/parsers h264/hevc (+áudio comum), demuxers mov/mp4/matroska,
  swscale. Saída em `core-transcode/src/main/cpp/ffmpeg/`. 4 .so ≈ 2,6 MB (avcodec 1,29 MB, avformat 394 KB, avutil 538 KB,
  swscale 370 KB) + librise_ingest.so 10 KB. APK arm64 debug: 51,5 MB (antes ~47 MB).
- Módulo `:core-transcode`: JNI mínimo em C (`rise_ingest.c`), `ProxyConverter` (FFmpeg decode → swscale direto nos planos do
  Image de entrada do MediaCodec → HEVC Main10/P010 se API 33+ e suportado; senão AVC/HEVC 8 bits). Mantém resolução, pts (VFR),
  rotação, tags de cor. Áudio AAC/AMR remuxado, resto → AAC 256k (≤2 canais). Proxy em `filesDir/converted/conv-<hash>.mp4`;
  Clip.originalUri guarda o original.
- Importação: arquivos com UnsupportedChroma/Unsupported10Bit abrem o diálogo "Converter para edição" (ConversionDialog),
  progresso com Cancelar + notificação (canal rise_convert).
- Testes: `tools/ffmpeg/host-test.sh` gera amostras 4:2:2 10 bits (H.264 VFR rotacionado + HEVC HLG) e valida o JNI no host
  (HostIngestTest) — passou. ProxyPlanTest unitário.
- Só no celular: layout de planos/P010 do encoder, recodificação de áudio, rotação no muxer, velocidade/temperatura,
  notificação. HDR→8 bits não faz tone mapping (mantém tags).
- Sobre: crédito FFmpeg LGPL 2.1+ e texto da licença em assets/licenses.

## 0.21.0 — export 10-bit 4:2:2, painel novo e render em segundo plano

- **Opções por aparelho** (`EncoderProbe` → `core.EncoderSupport` → `ExportOptions`): só aparece o que o MediaCodecList
  anuncia. HEVC 10 bits = Main10; HEVC 4:2:2 = encoder HEVC de hardware com `COLOR_FormatYUVP210` (não existe constante
  de perfil HEVC 4:2:2 pública); H.264 4:2:2 = `AVCProfileHigh422` + P210; APV = `video/apv` + `APVProfile422_10` (=1) + P210.
- **APV**: `MIMETYPE_VIDEO_APV`, `APVProfile422_10*` e `COLOR_FormatYUVP210` são **API 36**; o projeto compila com SDK 35
  (só android-35 instalado), então ficam como literais atrás de `SDK_INT >= 36`. Não verificado: se o MediaMuxer aceita APV
  em MP4 em aparelho real.
- **ProRes 422 HQ/Standard 10 bits** por software: FFmpeg `prores_ks` (LGPL, sem `--enable-gpl`) + muxer mov, áudio AAC
  (cópia) ou PCM s16le. build.sh agora habilita decoder aac, encoders prores_ks/pcm_s16le e muxer mov
  (libavcodec ≈ 1,50 MB).
- **Pipeline**: Media3 não entrega quadros 10 bits pós-efeitos fora do encoder, então rotas 4:2:2 usam um **intermediário**
  HEVC de alta taxa (2× bitrate, 80–150 Mb/s; 10 bits/KEEP_HDR se houver Main10) e depois:
  ProRes → `rise_prores.c`; APV/HEVC/H.264 4:2:2 → FFmpeg decode → swscale P210 → MediaCodec → MediaMuxer
  (`ProxyConverter.Target`). Perdas documentadas: uma geração extra de compressão; o croma 4:2:2 é reconstruído do 4:2:0.
- **10 bits 4:2:0 (padrão)**: `HDR_MODE_KEEP_HDR` quando 10 bits; fontes SDR continuam saindo SDR (Media3 não promove SDR
  para 10 bits). 8 bits mantém o tone-mapping para SDR de antes. Projetos antigos (sem índice 5) carregam como 8 bits.
- **Painel** (`export/ExportPanel.kt`): Resolução, fps, Qualidade visíveis; "Avançado" recolhido com codec (RiseDropdown),
  taxa de bits (TileSlider; ProRes mostra taxa fixa estimada), profundidade, croma, perfil ProRes e áudio do .mov.
  ProRes salva `.mov`/`video/quicktime`.
- **Render em segundo plano**: ExportService (foreground) + ExportBus (fase, início, painel/minimizado, concluído/resultado).
  `RenderHost` na raiz da MainActivity: aba de render (progresso, fase, tempo restante, minimizar/cancelar) e bolha
  arrastável dentro do app (mola dampingRatio 0,78 até a borda mais próxima, anel de progresso, ✓ ao terminar — toque
  abre o vídeo com ACTION_VIEW). Bloco inline antigo do editor removido.
- **Testes**: ExportOptionsTest; host-test ProRes (HostProresTest) com ffprobe: prores, profile HQ, apch, yuv422p10le,
  60 quadros, HLG/BT.2020, pcm_s16le 48 kHz 2 canais; Standard (apcn) + AAC — passou.
- **Só no celular** (não verificado): encode MediaCodec P210/APV real, velocidade do prores_ks em ARM, KEEP_HDR com os
  efeitos GL, arraste/mola da bolha, abrir resultado.
- Screenshots: ExportShots_exportNormal, exportAdvanced, bubbleOverEditor, renderTab.
- 2026-10-23: v0.22.0 (versionCode 37, branch dev-0.22, local, sem push/release) — DeX/tablet, mouse, teclado, S Pen.
  - Atalhos: motor único data-driven em core `shortcuts/` (`KysParser`, `KeyChord`, `RiseAction`, `Keymap`, `Keymaps.PREMIERE_COMMANDS`). Preset padrão "Premiere do Marce" = parse em runtime de `app/src/main/assets/keymaps/premiere-marce.kys` (recorte do .kys dele: só itens com tecla nos contextos global/timeline/source/program monitor; timeline vence global). Códigos .kys: `0x80000000|char` p/ teclas imprimíveis; códigos baixos p/ especiais (1 Espaço, 2 Backspace, 4 Enter, 7.. F1.., 0x23 Delete, 0x24 Home, 0x25 End, 0x26/0x27 PgUp/PgDn, 0x2A–0x2D setas). Extras Rise só entram em teclas livres ou cujo comando Premiere não existe no Rise (Ctrl+E editar original → Exportar; Ctrl+Alt+←/→ slip → ±1 s). Shift+setas ficam 5 quadros (mapa dele). Painéis 1–6 = Shift+1…6 (no mapa dele 1/2/3/6 = multicam e 4/5 = shuttle).
  - Z/D = ripple trim início→agulha / agulha→fim (`core/editing/RippleTrim.kt`, desloca overlays/textos/áudio livre/ajustes/marcadores). Q/W dele (trim sem ripple) não têm equivalente na trilha magnética.
  - App: `keys/EditorKeyboard.kt` (onKeyEvent na raiz do editor: só teclas não consumidas por campos), `keys/AppKeymap.kt` (KeyEvent↔KeyChord, layout-aware p/ ABNT ç), `MainActivity.onProvideKeyboardShortcuts` (lista Meta+/), Configurações › Atalhos.
  - Layout Expanded (WindowSizeClass ≥ 840 dp): coluna de ferramentas lateral | prévia + inspetor lado a lado | timeline mais alta. Manifest: resizeableActivity + configChanges (screenSize|smallestScreenSize|screenLayout|orientation|keyboard|keyboardHidden|navigation|density|uiMode) → redimensionar janela DeX não recria a Activity.
  - Mouse: hover (ToolButton, clipes), botão direito no clipe (Dividir/Duplicar/Excluir/Copiar/Colar efeitos), roda = rolar timeline, Ctrl+roda = zoom no ponteiro; drop de arquivos externos (requestDragAndDropPermissions → import).
  - S Pen: pontos da curva e alças de trim movem a 1/3 da velocidade com caneta (PEN_GAIN).
  - Prints: screenshots/0.22.0/ (dexEditor = arranjo real `ExpandedEditorLayout` com timeline/prévia simuladas, pois o VM real precisa de ExoPlayer).

## 0.22.1 (versionCode 38) — telas iniciais adaptadas ao DeX + bibliotecas de projetos
- Feedback do Marce no DeX real: editor ok; Home, Criar projeto e seletor de mídia apareciam "com cara de telefone" esticados.
- `designsystem/Adaptive.kt`: `screenWidth()` (WindowSizeClass Compact/Medium/Expanded, com fallback para `screenWidthDp` nos prints), `AdaptiveTokens` (FormMax 960, SettingsMax 880, Pill máx. 320, coluna lateral 240 dp) e `PillButton` (largura limitada) reaproveitado em Home, Criar projeto e seletor.
- Home: Medium/Expanded = coluna lateral de bibliotecas + grade `GridCells.Adaptive(200.dp)`, cabeçalho compacto com pílula "+ Novo projeto". Celular = hero compacto, bibliotecas como chips no topo, grade de 2 colunas com cards menores (16:9).
- Criar projeto: em tela larga, duas colunas (prévia do formato à esquerda, campos à direita) com largura máx. 960 dp; mostra "em <biblioteca>".
- Seletor de mídia: `GridCells.Adaptive(180.dp)` em tela larga (3 colunas fixas no celular), abas com largura limitada e "Adicionar" em pílula à direita.
- Configurações: conteúdo centralizado, largura máx. 880 dp.
- Bibliotecas: `core/library/ProjectLibraries.kt` (regras puras + testes) e `LibraryStore` (filesDir/libraries.json v1, mesmo esquema JSON/AtomicFile dos projetos, sem Room). Migração: projetos sem biblioteca vão para "Padrão" (id `padrao`), criada sob demanda (inclusive ao criar o 1º projeto). Criar/renomear biblioteca; excluir vazia direto; com projetos pede confirmação e move para Padrão; Padrão não pode ser excluída (só renomeada). Card do projeto: "Mover para <biblioteca>". Duplicar mantém a biblioteca. Busca e Recentes/Favoritos filtram dentro da biblioteca selecionada. Novo projeto entra na biblioteca selecionada.
- Diálogo de nome (`NameDialog`/`NameDialogBody`) compartilhado entre nova biblioteca, renomear biblioteca e renomear projeto.
- Testes: core 218, app 111 (novos: ProjectLibrariesTest, 11). Prints em screenshots/0.22.1/ (Release0221PhoneShots / Release0221DexShots, DeX = 1024×576 dp).
- Não verificado em aparelho: tudo acima (layout real no DeX, persistência de libraries.json, menus com mouse). A biblioteca selecionada não persiste entre aberturas do app (volta para a primeira).

## Performance (0.22.2, branch perf-timeline)

> **Measured on the box (JVM 17 / Paparazzi layoutlib), not on the tablet.** Absolute times will differ on device; ratios are what matter.
> Fixture: `PerfFixture.marce(seed=22)` — 47 min, 2000 multicam clips (0.5–5 s, 4 cams), 80 overlays, 40 texts,
> 1 continuous voice track + 12 music + 120 SFX, 60 markers (`app/src/test/resources/perf/marce-45min.json`, 2.5 MB).
> Run: `./gradlew :core:test -Dperf=true` and `./gradlew :app:testDebugUnitTest -Dperf=true --tests '*TimelinePerfShots*'`.

### Core (median of runs, time / allocated per op)

| Benchmark | Before | After |
|---|---|---|
| ripple trim Z | 579 ms / 2.46 GB | 0.154 ms / 24 KB |
| ripple trim D | 520.7 ms / 2.46 GB | 0.151 ms / 23 KB |
| ripple trim Z, 200 linked audio | 609.5 ms / 2.46 GB | 0.897 ms / 409 KB |
| ripple delete | 263 ms / 1.23 GB | 0.309 ms / 53 KB |
| split | 0.586 ms / 1278 KB | 0.273 ms / 45 KB |
| 100 edits + undo + redo | 0.262 ms / 13 KB | 0.137 ms / 18 KB |
| AudioSchedule (1 frame) | 33.6 ms / 163 MB | 0.040 ms / 2 KB |
| Project.durationMs (new copy) | 0.368 ms / 1218 KB | 0.132 ms / 0 KB |
| naive layout | 0.379 ms / 1219 KB | 0.148 ms / 0 KB |
| visible range (TimelineIndex) | — | 0.003 ms lookup, 0.37 ms build |
| toComposition (core, not Media3) | 2.96 ms | 3.36 ms (noise) |
| ProjectStore.save | 61.9 ms / 68 MB | 58.1 ms / 59 MB |
| ProjectStore.load | 44.4 ms / 68 MB | 41.3 ms / 68 MB |
| **0.23.0** commit on main thread (was sync `store.save`) | 58.1 ms | 0.002 ms (`SaveQueue.submit`) |
| **0.23.0** flush on onStop/leave (pending edit) | — | 43 ms (blocking, once) |
| **0.23.0** waveform per draw (walk all 4096 samples) | 0.040 ms | 0.008 ms (cached peaks; rebuild 0.061 ms per zoom level/trim) |

### Timeline UI (DeX 1920×1080, real TimelineStage)

| Scenario | Before | After |
|---|---|---|
| normal zoom: TimelineClip calls / emitted | 4506 / 40 | 40 / 40 |
| min zoom: calls / emitted | 4506 / 856 | 856 / 856 |
| scroll 30 frames: calls per frame, entry rebuilds | 2253, 31 | 21, 1 |
| scroll ms/frame (incl. layoutlib render) | 75.6 | 57.5 |
| playhead 30 frames: calls/frame, ms/frame | 145, 32 | 1, 29.2 |

### Fixes
- `SeparateAudio.syncAll` was O(n²) (per-audio fold over clips) → single O(n) pass with id map; early exit with no links.
- `Clip.durationMs` fast path without speed points; `Project.durationMs` lazy; `audibleAudio()` computes duration once.
- New `TimelineIndex` (prefix/running-max spans + binary search) and app `LaneIndex`: the stage composes only clips in the viewport, wrapped in `key(id)`.
- `timelineEntries` memoized on (project, layer, selection, trimDraft, moving); lanes/empty-lane derived from the index instead of O(n) scans per recomposition.
- Snapshot on save copies the file instead of read/write text.

### Device-only (not measurable here)
Real frame time/jank on the Tab (Choreographer/Macrobenchmark), thumbnail decode and the 96-entry LruCache hit rate, waveform Canvas draw (walks all samples), ExoPlayer/Media3 composition and seeking, and the **synchronous save on commit** (~60 ms on JVM for 2000 clips, likely several × on device — the next candidate is moving save off the main thread).

## 0.23.0 (versionCode 40, branch v0.23.0, local — sem push/release)
- **Salvamento em background** (`editor/SaveQueue.kt`): `EditorDocument.commit`/undo/redo publicam na hora e enfileiram; uma thread única "rise-save" grava (serializado, debounce 400 ms, o mais novo vence), escrita atômica continua em `ProjectStore` (AtomicFile + snapshot). `flush()` bloqueia até gravar: `MainActivity.onStop`, voltar para a Home (`home()`), `reset` para outro projeto e `onCleared` (close). Falha de escrita mantém o projeto pendente (retry no próximo submit/flush) + mensagem "Não foi possível salvar". Testes: SaveQueueTest (debounce, flush espera, sem sobreposição, retry). Mudança de contrato: antes "salvo antes de publicar"; agora uma edição pode ficar até ~400 ms só em memória — processo morto à força nesse intervalo (sem onStop) perde essa última edição.
- **Waveform**: `core/audio/WavePeaks` — picos por bucket calculados 1x por (amostras, trim, nível de zoom potência de 2, máx. 4096) e reutilizados em cada draw. Observação: o `MediaAssets.waveform` atual só extrai 64 bins por arquivo, então o ganho real hoje é pequeno; a estrutura já suporta formas de onda densas.
- **Estabilizador**: ícone liga/desliga com estados visuais distintos (`PanelIconButton(checked=)`/`PanelAction(checked=)`: ligado = círculo preenchido na cor primária com ícone escuro; desligado = contorno + ícone apagado), `contentDescription` "Estabilização ligada — desligar"/"…desligada — ligar" + `stateDescription` Ligado/Desligado, `Role.Switch`. "Força do Warp" virou `Stabilization.warpStrength` (independente de `strength` = Intensidade); `warpAmount = rollingShutter × warpStrength`. JSON `stabilization.warp`; projetos antigos herdam o valor de `strength` (era o mesmo slider). Teste: Release0230Shots.warpMigration. Efeito: projetos antigos com Warp e Intensidade < 100% passam a ter o warp multiplicado por esse valor (antes a força do warp não chegava ao shader).
- **Reverse com áudio**: `media/ReverseAudio` decodifica (MediaExtractor/MediaCodec → PCM 16-bit, float convertido) a mesma janela de fonte dos quadros (`ReverseMedia.window`, alinhada ao fim), inverte por quadro de amostra (`reverseFrames`), grava WAV e entra como sequência de áudio separada na Composition (vídeo = sequência de imagens). Sem faixa de áudio → trilha silenciosa como antes. Cache de reverse ganhou sufixo `-av` (reversos antigos são refeitos).
- **Rotação** (freeze e reverse): `media/UprightFrames` + `core/media/FrameRotation.pending` — gira o quadro do MediaMetadataRetriever pelo `METADATA_KEY_VIDEO_ROTATION` quando ele volta "deitado" (aspecto igual ao armazenado em 90/270). 180° não é detectável pelo tamanho e fica a cargo do retriever. Cache do freeze ganhou sufixo `-r`. Testes: ReverseMediaTest (90/270, janela, WAV) e Release0230Shots.uprightRotation90And270 (Bitmap real no layoutlib).
- **Biblioteca lembrada**: `ProjectLibrary` grava a selecionada em SharedPreferences `rise_home/selectedLibrary`; na abertura usa `ProjectLibraries.resolveSelected` (lembrada → Padrão → primeira → padrao). Testado em ProjectLibrariesTest.
- Testes: core 231, app 238 (0 falhas). Prints: screenshots/0.23.0/. Medições no box (JVM), não no tablet.
- Não verificado em aparelho: reverse com áudio (decoders reais, AAC/Opus, sincronismo audível), detecção de rotação em ROMs que já giram o quadro, tempo real do flush no onStop, persistência da biblioteca.

## 0.26.0 (versionCode 43) — legendas com fluxo

**Motor (core/CaptionFlow.kt + text/FlowRenderer.kt):** um único renderer Canvas, usado pela prévia
(PreviewEditLayer) e pelo overlay de exportação Media3 (StyledTextOverlay via TextRenderer.render, quando
`style.flow != NONE`).
- Motion blur direcional no eixo X ou Y: 9 amostras ao longo do eixo, com peso maior no centro; quantidade
  animada em px (referência de 1080 px de altura).
  Blur gaussiano com BlurMaskFilter.
- Várias fontes por legenda: as palavras de destaque usam `secondaryFont`/`secondaryWeight`.
  Regra automática em `WordRoles`: listas curtas de palavras PT/EN (emotivas, ênfase, temáticas) mais
  heurísticas (CAIXA ALTA, "!", números, palavras com 9 letras ou mais; palavras de função contam como filler).
  Override manual por palavra em `TextLayer.fontOverrides` (índice do token → destaque), salvo em ProjectStore
  como "fo". Não é copiado pelo aplicar-a-todas.
- Escala por palavra (`FlowMotion.sizeFactor` / `hyperWidth`), tracking animado (`FlowFrame.tracking`, em em)
  e layout cluster levemente fora do eixo (`clusterOffset` por linha).
- Agrupamento das frases (`FlowGroups`): corta na pontuação, em pausas acima de 350 ms ou em `maxWords`.
  Só o grupo atual é desenhado; o grupo anterior continua visível durante o rabo da saída (crossfade ou slide).
  O tamanho do bitmap é fixo pela legenda inteira (grupo mais alto), para a escala ficar estável.
- Novos campos do TextStyle (StyleJson): `flow`, `font2`, `wght`, `wght2`, `caps`, `maxWords`, `blurScale`.

**Presets (TextLooks, seção "Estilos com fluxo" na grade):**
- Cluster: Montserrat 900 em minúsculas, Caveat nas palavras emotivas/ênfase (pop em ciano), tracking −4%.
  Entrada por palavra: escala 0.6→1.15→1, sobe de +15% e blur Y de 15 px→0 em 140 ms. Corte seco no fim da frase.
- Hiper-escala: Montserrat 800, até 3 palavras empilhadas; a largura alvo vai de 20% (filler) a 85% (ênfase).
  Escala 0.7→1.1→1 em 90 ms, opacidade instantânea; palavra ativa em #FFD700.
- Serifa cinema: Poppins Medium, com Playfair 700 nas palavras temáticas; glow branco de 15% e tracking +3%.
  Fade de 280 ms (out-cubic) subindo de +20%, com blur gaussiano de 10 px→0. Crossfade de 150 ms.
- Velocidade: Oswald 700, com as palavras de ênfase em CAIXA ALTA; palavra ativa em #F4D03F, escala 1.05.
  Desliza de ±50% da largura (o lado segue a posição final) com blur X de ~36 px, expo-out em 200 ms.
  Nas palavras de ênfase, o tracking vai de 0.6 em→0 com mola (overshoot leve) em 250 ms. Sai deslizando com blur.

**UI:**
- Texto: GraphicSurface "Fonte por palavra" com chips de cada palavra na fonte resolvida
  (toque: auto → base → destaque).
- Animação: RiseDropdown Fluxo/Caixa e TileSlider "Desfoque de movimento"/"Palavras por grupo".
  Os cards por palavra ficam ocultos quando há fluxo.

**Fontes (OFL, verificadas no METADATA.pb do google/fonts @e7db6ca):** Caveat (variável), Oswald (variável) e
Poppins Medium, em subset latino com fontTools. Montserrat Black e Playfair Bold vêm das fontes variáveis que já
estavam no app, pelo eixo wght: `TextFonts.typeface(..., weight)`.

**Testes:** core 275 (CaptionFlowTest +11), app 190 (Release0260 phone/DeX +12). Os baselines do Release0250
foram regravados (grade e aba Animação mudaram de propósito).
Prints em screenshots/0.26.0/.

**APK:** rise-edit-0.26.0-arm64-debug.apk, 63,306,033 B, só arm64, chave de debug. Medido no box, não no aparelho.

**Limitações:**
- Os overrides são por índice de token: editar o texto pode deslocá-los.
- O motion blur é feito por amostras: pode haver leve "ghosting" com blur grande.
- A rotação/posição do cluster é determinística, não aleatória.
- O terço inferior do Serifa cinema depende da posição do layer (o preset não muda a posição).
- O custo por frame no export é maior: até 9 desenhos por palavra durante o blur, mas só nos ~100–200 ms de entrada.

## 0.25.0 (versionCode 42, branch v0.25.0, local — sem push/release)

Feedback 0.24.0: legendas demoravam; miniaturas de estilo em baixa resolução.

1. **Velocidade das legendas** — causa principal: whisper.cpp compilava em -O0 no APK debug. Agora
   `-O3 -DNDEBUG` + `armv8.2-a+dotprod+fp16` no arm64 (`WhisperNative.cpuSupported` exige asimddp/fphp).
   VAD por energia (`core/SpeechChunks`: quadros 30 ms, limiar adaptativo, ponte 450 ms, padding 250 ms)
   corta silêncio e cola trechos ≤ 28 s com timestamps remapeados. Legendas aparecem por trecho
   (`partialSubtitles` via attach, sem undo; o final é UM passo de desfazer). Threads = núcleos grandes
   (`CpuTopology.bigCores`, cpufreq ≥ 70% do topo, 2..8). Modelo "Rápido (Tiny q5)" baixado sob
   demanda com SHA-256. Bench no box (x86, 8 threads, áudio 80 s com 46 s de fala):
   base q5 debug inteiro 29,5 s → release+trechos 1ª legenda 0,48 s / total 1,08 s; tiny q5 0,31 / 0,61 s.
2. **Animações** — `WordAnimation` (pop com mola ζ 0,72, karaokê, digitação, subir+fade, bounce, zoom
   na palavra-chave) por palavra ou linha (`WordUnit`), ritmo `wordMs`; entrada/saída com ease-out
   cúbico (nada linear). Mesmo renderer na prévia e exportação (`TextRenderer.drawWords`).
3. **Estilos/fontes** — 16 looks (`core/TextLooks`): Clássica, Caixa por palavra, Contorno grosso,
   Sombra, Gradiente, Podcast, Canal, Karaokê, Digitação, Elegante, Editorial, Neon, Palavra-chave,
   Bounce, Minimal, Livro. Miniaturas renderizadas no tamanho real em px (densidade) em vez de 220 px
   ampliados. "Meus estilos" em `filesDir/text-styles.json`. 12 fontes novas OFL (Manrope, DM Sans,
   Outfit, Plus Jakarta Sans, Sora, Space Grotesk, Cormorant Garamond, DM Serif Display, Fraunces,
   Libre Caslon Text, Lora, Instrument Serif) de google/fonts@e7db6ca (METADATA license "OFL"),
   eixos não-wght fixados e subset Latin (pyftsubset 4.65); as antigas também em subset:
   assets de fontes 2.299.948 B → 1.980.784 B mesmo com 12 a mais.
4. **Redesign** — `TextStudio` (text/TextTabs.kt) com SegmentedTabs Texto/Estilo/Animação, ActionBar
   só ícones (salvar estilo, info, reset vermelho separado), GraphicSurface, TileGrid em 2 colunas,
   RiseDropdown. Usado pelo editor de texto; o painel de legendas abre o estúdio ("Estilo e animação").
5. **Aplicar a todas** — legenda selecionada: estilo/cor/palavra falada/tamanho/posição vão para toda a
   faixa (`captionGroup`, ou legendas sem grupo) por padrão; "Só esta" = exceção. Prévia ao vivo
   (`previewItems(draftLookAll)`), commit em UM `document.edit` (`CaptionScope.apply`). Texto comum
   segue individual.

APK arm64: 65.540.282 B (0.24.0) → 63.121.352 B. Testes: core 264 (1 skip), app 178 (2 skip).
Limitações: VAD por energia (não Silero); dotprod exige ARMv8.2 (fallback desativa whisper em CPUs
antigas); histórico de undo gravado durante a transcrição pode conter legendas parciais; exceções
"Só esta" são sobrescritas se depois aplicar a todas.

## 0.24.0 (versionCode 41, branch v0.24.0, local — sem push/release)
Um commit por item (29feb17, 53485fa, 9cabefe, 3f2af95, d8a32c1) + versão/notas/prints.
- **1. Formato** (`tools/FormatPanel.kt`, `core/FrameFormat.kt`, `composition/BackgroundFitEffect.kt`): abas Proporção / Enquadrar / Fundo, cartões de proporção (Original, 9:16, 1:1, 4:5, 16:9, 21:9, Livre 0.4–2.5), editor de enquadramento com janela arrastável/pinça/giro, TileGrid de Zoom/Rotação/Posição, fundo Preto/Cor/Desfoque (desfoque + escurecer) aplicado na composição (prévia e export). Projeto ganhou `background` (JSON "bg").
- **2. Reenquadrar automático** (ML Kit `com.google.mlkit:face-detection:16.1.7`, modelo embutido; Apache 2.0): `media/SubjectDetector` amostra 1 quadro a cada 200 ms (máx. 600, 640 px), centro ponderado por área dos rostos; `core/motion/Reframe` preenche lacunas, suaviza (gaussiana 900 ms), zona morta e Douglas–Peucker → keyframes de X em modo Preencher. Só rostos (sem objetos) para limitar o APK.
- **3. Legendas whisper.cpp** (MIT, já estava no APK desde antes): modelos baixados sob demanda do Hugging Face (`ggerganov/whisper.cpp`), padrão **Base q5_1 (59,7 MB)**, opção Small q5_1 (190 MB) e os antigos; progresso em MB/%, **SHA-256 conferido** durante o download (arquivo .part apagado se não confere) e uma vez para modelos antigos (marca `.sha256-ok`). Idioma padrão PT-BR. `rise_whisper.cpp` emite tempos por token → `Subtitles.parse` junta em palavras; cada legenda (TextLayer) guarda `words` + `highlightColor` (JSON "words"/"hl"); a palavra falada é destacada (amarelo) no export e na prévia; editor de tempos por palavra (Início/Fim, limitado pelos vizinhos) no painel Legendas.
- **4. Proxies**: `core/ProxyPolicy` (mídia pesada = acima de 1080p/4K, 10/12 bits, 4:2:2/4:4:4, bitrate > 60 Mbps estimado por tamanho/duração), Configurações › Prévia › Proxies: automático, Resolução 720p/1080p, Codec H.264 ou HEVC 8 bits (Main; cai para H.264 se o aparelho não tiver encoder HEVC), "Apagar proxies não usados" com tamanho do cache. Geração **em segundo plano** (`editor/ProxyCoordinator`, não bloqueia mais a importação) com a bolha de render (ProxyBus; toque abre cartão com Cancelar). Pílula **"Usar proxies"/"Original"** na prévia (`Project.useProxies`, sem passo de desfazer). Exportação sempre lê o original (proxy opcional = `proxyRequired=false`; cópias de compatibilidade obrigatórias continuam como antes). Proxy ligado ao original por uri+tamanho+mtime+spec no cache.
- **5. Marcadores**: M = adicionar na agulha (vem do `premiere-marce.kys`: `cmd.set.marker`; Shift+M próximo, Ctrl+Shift+M anterior — sem conflito, testado em MarkerKeysTest); reaproveita marcador a ≤150 ms. Painel Marcadores: lista com cor/tempo/nome, nome e 8 cores editáveis, anterior/próximo, remover; cor na régua da timeline. **Exportar capítulos do YouTube**: linhas `00:00 Título` (H:MM:SS acima de 1 h), insere "00:00 Introdução" se o primeiro marcador não estiver no zero (avisando), avisa < 3 capítulos e capítulo < 10 s (regras de support.google.com/youtube/answer/9884579); Copiar / Compartilhar.
- APK arm64: 0.23.0 52.171.864 B (49,8 MiB) → 0.24.0 65,5 MB (62,5 MiB): +13,4 MB, quase tudo ML Kit (libface_detector_v2_jni.so 8,5 MB + modelos 3,8 MB), dex +0,8 MB; whisper +0 (lib já existia, modelos fora do APK).
- Testes: core e app passando; Paparazzi re-gravado (baselines locais, fora do git). Prints: screenshots/0.24.0/ (celular e DeX). Medições no box (JVM/layoutlib), não no tablet.
- Não verificado em aparelho: ML Kit em vídeo real (tempo/precisão), download real do modelo + transcrição PT-BR e sincronismo palavra a palavra, encoder HEVC do proxy e ganho de fluidez, bolha de proxy junto com export, compartilhamento dos capítulos, tecla M no teclado do DeX.
