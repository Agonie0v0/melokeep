package paige.navic.ui.screen.lyrics.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.koin.compose.koinInject
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.melokeep.CompactInlineChoiceRow
import paige.navic.melokeep.CompactLabeledSliderRow
import paige.navic.melokeep.LyricsColorSwatchRow
import paige.navic.melokeep.StatusBarToggleChip
import paige.navic.ui.theme.LocalMeloLiquidGlass
import paige.navic.ui.theme.meloGlassSurface
import paige.navic.ui.theme.tabularNums
import kotlin.math.roundToInt

internal val PlayerLyricsColorPresets: List<Pair<String, Color>> = listOf(
	"" to Color(0xFFFFFFFF),
	"#FFE082" to Color(0xFFFFE082),
	"#80DEEA" to Color(0xFF80DEEA),
	"#F48FB1" to Color(0xFFF48FB1),
	"#A5D6A7" to Color(0xFFA5D6A7),
	"#CE93D8" to Color(0xFFCE93D8)
)

internal const val DEFAULT_LYRICS_FONT_SIZE_SP = 28f
internal const val DEFAULT_LYRICS_ACTIVE_COLOR_HEX = ""
internal const val DEFAULT_LYRICS_INACTIVE_ALPHA = 0.45f
internal const val DEFAULT_LYRICS_TEXT_ALIGN = "start"
internal const val DEFAULT_LYRICS_LINE_SPACING_DP = 12f

fun parseLyricsHexColor(rawHex: String): Color? {
	val cleaned = rawHex.trim().removePrefix("#")
	if (cleaned.isEmpty()) return null
	val argb = when (cleaned.length) {
		6 -> {
			val rgb = cleaned.toLongOrNull(16) ?: return null
			0xFF000000L or rgb
		}
		8 -> cleaned.toLongOrNull(16) ?: return null
		else -> return null
	}
	return Color(argb.toInt())
}

fun normalizeLyricsHexInput(raw: String): String? {
	val cleaned = raw.trim().removePrefix("#").uppercase()
	if (cleaned.isEmpty()) return ""
	if ((cleaned.length == 6 || cleaned.length == 8) && cleaned.all { it in '0'..'9' || it in 'A'..'F' }) {
		return "#$cleaned"
	}
	return null
}

fun resetLyricsStylePreferences(preferenceManager: PreferenceManager) {
	preferenceManager.lyricsFontSizeSp = DEFAULT_LYRICS_FONT_SIZE_SP
	preferenceManager.lyricsActiveColorHex = DEFAULT_LYRICS_ACTIVE_COLOR_HEX
	preferenceManager.lyricsInactiveAlpha = DEFAULT_LYRICS_INACTIVE_ALPHA
	preferenceManager.lyricsTextAlign = DEFAULT_LYRICS_TEXT_ALIGN
	preferenceManager.lyricsLineSpacingDp = DEFAULT_LYRICS_LINE_SPACING_DP
}

@Composable
internal fun PlayerLyricsHighlightColorSection(
	preferenceManager: PreferenceManager,
	resetVersion: Int = 0,
	modifier: Modifier = Modifier
) {
	val focusManager = LocalFocusManager.current
	val activeColorHex = preferenceManager.lyricsActiveColorHex
	val normalizedActiveHex = activeColorHex.trim().uppercase()
	val hasCustomHex = normalizedActiveHex.isNotEmpty() &&
		PlayerLyricsColorPresets.none { it.first.equals(normalizedActiveHex, ignoreCase = true) }

	var hexInput by remember { mutableStateOf(activeColorHex) }
	var customHexExpanded by remember { mutableStateOf(hasCustomHex) }

	LaunchedEffect(activeColorHex) {
		if (hexInput.trim().uppercase() != normalizedActiveHex) {
			hexInput = activeColorHex
		}
		if (hasCustomHex) {
			customHexExpanded = true
		}
	}

	LaunchedEffect(resetVersion) {
		if (resetVersion > 0) {
			customHexExpanded = false
			hexInput = DEFAULT_LYRICS_ACTIVE_COLOR_HEX
			focusManager.clearFocus()
		}
	}

	val customParsedColor = remember(hexInput) { parseLyricsHexColor(hexInput) }
	val isHexInvalid = hexInput.isNotBlank() && customParsedColor == null

	Column(
		modifier = modifier.fillMaxWidth(),
		verticalArrangement = Arrangement.spacedBy(8.dp)
	) {
		Row(
			modifier = Modifier.fillMaxWidth(),
			horizontalArrangement = Arrangement.SpaceBetween,
			verticalAlignment = Alignment.CenterVertically
		) {
			Row(
				horizontalArrangement = Arrangement.spacedBy(8.dp),
				verticalAlignment = Alignment.CenterVertically
			) {
				Text(
					text = "高亮歌词颜色",
					style = MaterialTheme.typography.bodyMedium,
					fontWeight = FontWeight.Medium,
					color = MaterialTheme.colorScheme.onSurface
				)
				Text(
					text = normalizedActiveHex.ifBlank { "默认纯白" },
					style = MaterialTheme.typography.labelMedium.tabularNums(),
					fontWeight = FontWeight.SemiBold,
					color = if (normalizedActiveHex.isBlank()) {
						MaterialTheme.colorScheme.onSurfaceVariant
					} else {
						MaterialTheme.colorScheme.primary
					}
				)
			}
			StatusBarToggleChip(
				label = "自定义",
				checked = customHexExpanded,
				onClick = {
					if (customHexExpanded) {
						focusManager.clearFocus()
					}
					customHexExpanded = !customHexExpanded
				}
			)
		}

		LyricsColorSwatchRow(
			presets = PlayerLyricsColorPresets,
			selectedHex = normalizedActiveHex,
			onSelect = { hex ->
				preferenceManager.lyricsActiveColorHex = hex
				hexInput = hex
				customHexExpanded = false
				focusManager.clearFocus()
			}
		)

		AnimatedVisibility(
			visible = customHexExpanded,
			enter = fadeIn(tween(160)) + expandVertically(tween(180)),
			exit = fadeOut(tween(140)) + shrinkVertically(tween(160))
		) {
			val previewDotColor = customParsedColor
				?: parseLyricsHexColor(activeColorHex)
				?: Color.White
			OutlinedTextField(
				value = hexInput,
				onValueChange = { raw ->
					val filtered = raw
						.filter { it == '#' || it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
						.take(9)
					hexInput = filtered
					normalizeLyricsHexInput(filtered)?.let { normalized ->
						preferenceManager.lyricsActiveColorHex = normalized
					}
				},
				singleLine = true,
				shape = RoundedCornerShape(10.dp),
				textStyle = MaterialTheme.typography.bodyMedium.tabularNums(),
				label = { Text("自定义 Hex（留空为默认）") },
				placeholder = { Text("例如 #FFE082 或 #FF80DEEA") },
				leadingIcon = {
					Box(
						modifier = Modifier
							.size(18.dp)
							.clip(CircleShape)
							.background(previewDotColor)
							.border(
								width = 1.dp,
								color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
								shape = CircleShape
							)
					)
				},
				isError = isHexInvalid,
				supportingText = if (isHexInvalid) {
					{ Text("请输入 6 位或 8 位十六进制颜色，如 #FFE082") }
				} else {
					null
				},
				keyboardOptions = KeyboardOptions(
					autoCorrectEnabled = false,
					imeAction = ImeAction.Done
				),
				keyboardActions = KeyboardActions(
					onDone = { focusManager.clearFocus() }
				),
				modifier = Modifier.fillMaxWidth()
			)
		}
	}
}

@Composable
fun LyricsStyleCustomizationControls(
	preferenceManager: PreferenceManager,
	showResetButton: Boolean = true,
	modifier: Modifier = Modifier
) {
	LyricsStyleCustomizationControlsContent(
		preferenceManager = preferenceManager,
		showResetButton = showResetButton,
		resetVersion = 0,
		modifier = modifier
	)
}

@Composable
private fun LyricsStyleCustomizationControlsContent(
	preferenceManager: PreferenceManager,
	showResetButton: Boolean,
	resetVersion: Int,
	modifier: Modifier = Modifier
) {
	var localResetVersion by remember { mutableIntStateOf(0) }
	val effectiveResetVersion = resetVersion + localResetVersion

	val fontSizeSp = preferenceManager.lyricsFontSizeSp.coerceIn(18f, 40f)
	val lineSpacingDp = preferenceManager.lyricsLineSpacingDp.coerceIn(4f, 32f)
	val inactiveAlpha = preferenceManager.lyricsInactiveAlpha.coerceIn(0.2f, 0.85f)
	val textAlign = if (preferenceManager.lyricsTextAlign == "center") "center" else "start"

	CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
		Column(
			modifier = modifier,
			verticalArrangement = Arrangement.spacedBy(10.dp)
		) {
			CompactLabeledSliderRow(
				title = "歌词字号",
				valueText = "${fontSizeSp.roundToInt()} sp",
				value = fontSizeSp,
				valueRange = 18f..40f,
				onValueChange = { value ->
					preferenceManager.lyricsFontSizeSp = value.coerceIn(18f, 40f)
				}
			)

			CompactLabeledSliderRow(
				title = "歌词行间距",
				valueText = "${lineSpacingDp.roundToInt()} dp",
				value = lineSpacingDp,
				valueRange = 4f..32f,
				onValueChange = { value ->
					preferenceManager.lyricsLineSpacingDp = value.coerceIn(4f, 32f)
				}
			)

			CompactLabeledSliderRow(
				title = "非高亮透明度",
				valueText = "${(inactiveAlpha * 100f).roundToInt()}%",
				value = inactiveAlpha,
				valueRange = 0.2f..0.85f,
				onValueChange = { value ->
					preferenceManager.lyricsInactiveAlpha = value.coerceIn(0.2f, 0.85f)
				}
			)

			CompactInlineChoiceRow(
				label = "对齐方式",
				options = listOf("start" to "左对齐", "center" to "居中"),
				selectedKey = textAlign,
				onSelect = { key -> preferenceManager.lyricsTextAlign = key }
			)

			PlayerLyricsHighlightColorSection(
				preferenceManager = preferenceManager,
				resetVersion = effectiveResetVersion
			)

			if (showResetButton) {
				OutlinedButton(
					onClick = {
						resetLyricsStylePreferences(preferenceManager)
						localResetVersion++
					},
					shape = RoundedCornerShape(10.dp),
					contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
					modifier = Modifier
						.fillMaxWidth()
						.height(34.dp)
				) {
					Text(
						text = "恢复默认歌词样式",
						maxLines = 1,
						softWrap = false,
						overflow = TextOverflow.Ellipsis
					)
				}
			}
		}
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsStyleBottomSheet(
	presented: Boolean,
	onDismissRequest: () -> Unit
) {
	if (!presented) return
	val preferenceManager = koinInject<PreferenceManager>()
	val sheetState = rememberBottomSheetState(
		initialValue = SheetValue.Hidden,
		enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
	)
	var resetVersion by remember { mutableIntStateOf(0) }

	ModalBottomSheet(
		onDismissRequest = onDismissRequest,
		sheetState = sheetState,
		containerColor = if (LocalMeloLiquidGlass.current) {
			MaterialTheme.colorScheme.meloGlassSurface
		} else {
			MaterialTheme.colorScheme.surfaceContainerLow
		}
	) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.verticalScroll(rememberScrollState())
				.navigationBarsPadding()
				.padding(horizontal = 20.dp)
				.padding(bottom = 20.dp)
		) {
			Row(
				modifier = Modifier.fillMaxWidth(),
				horizontalArrangement = Arrangement.SpaceBetween,
				verticalAlignment = Alignment.CenterVertically
			) {
				Text(
					text = "歌词样式",
					style = MaterialTheme.typography.titleMedium,
					fontWeight = FontWeight.SemiBold
				)
				TextButton(
					onClick = {
						resetLyricsStylePreferences(preferenceManager)
						resetVersion++
					}
				) {
					Text("恢复默认")
				}
			}

			Spacer(Modifier.height(6.dp))

			LyricsStyleCustomizationControlsContent(
				preferenceManager = preferenceManager,
				showResetButton = false,
				resetVersion = resetVersion,
				modifier = Modifier.fillMaxWidth()
			)
		}
	}
}
