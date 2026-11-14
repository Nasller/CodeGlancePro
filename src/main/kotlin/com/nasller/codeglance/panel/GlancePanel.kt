package com.nasller.codeglance.panel

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.ex.RangeHighlighterEx
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiDocumentManager
import com.intellij.ui.scale.DerivedScaleType
import com.intellij.ui.scale.ScaleContext
import com.intellij.util.Range
import com.nasller.codeglance.EditorInfo
import com.nasller.codeglance.config.CodeGlanceConfig.Companion.getWidth
import com.nasller.codeglance.config.CodeGlanceConfigService
import com.nasller.codeglance.config.enums.EditorSizeEnum
import com.nasller.codeglance.listener.GlanceListener
import com.nasller.codeglance.listener.HideScrollBarListener
import com.nasller.codeglance.panel.scroll.CustomScrollBarPopup
import com.nasller.codeglance.panel.scroll.ScrollBar
import com.nasller.codeglance.panel.vcs.MyVcsPanel
import com.nasller.codeglance.render.BaseMinimap.Companion.fromRasterSize
import com.nasller.codeglance.render.BaseMinimap.Companion.getMinimap
import com.nasller.codeglance.render.BaseMinimap.Companion.toRasterCoordinate
import com.nasller.codeglance.render.BaseMinimap.Companion.toRasterSize
import com.nasller.codeglance.render.MarkState
import com.nasller.codeglance.render.ScrollState
import java.awt.*
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.math.max
import kotlin.math.min

class GlancePanel(info: EditorInfo) : JPanel(), Disposable {
	val editor = info.editor
	val project = editor.project ?: ProjectManager.getInstance().defaultProject
	var originalScrollbarWidth = editor.scrollPane.verticalScrollBar.preferredSize.width
	var lineCount = lineCount()
	val psiDocumentManager: PsiDocumentManager = PsiDocumentManager.getInstance(project)
	val config = CodeGlanceConfigService.Config
	val scrollState = ScrollState()
	val isDefaultDisable
		get() = config.disabled || (lineCount !in config.minLinesCount..config.maxLinesCount && !config.outLineEmpty)
	val myPopHandler = CustomScrollBarPopup(this)
	val hideScrollBarListener = HideScrollBarListener(this)
	val scrollbar = ScrollBar(this)
	val markState = MarkState(this)
	var myVcsPanel: MyVcsPanel? = null
	var isReleased = false
	private var additionalPageAtBottomBeforeFill: Boolean? = null
	val scaleContext = ScaleContext.create(this)
	val minimap = updateScrollState().run { editor.editorKind.getMinimap(this@GlancePanel) }
	init {
		EditorUtil.disposeWithEditor(editor, this)
		Disposer.register(this, GlanceListener(this))
		isOpaque = false
		isVisible = !isDefaultDisable
		markState.refreshMarkCommentHighlight(editor)
		editor.putUserData(CURRENT_GLANCE, this)
		editor.putUserData(CURRENT_GLANCE_PLACE_INDEX, if (info.place == BorderLayout.LINE_START) PlaceIndex.Left else PlaceIndex.Right)
		if(scrollState.documentHeight > 0 && scrollState.pixelsPerLine > 0) {
			refreshDataAndImage()
		}
	}

	fun refresh() {
		preferredSize = if(!config.hoveringToShowScrollBar) getConfigSize() else Dimension(0,0)
		revalidate()
		repaint()
	}

	fun refreshImage() = minimap.updateMinimapImage()

	fun refreshDataAndImage() {
		preferredSize = if(!config.hoveringToShowScrollBar) getConfigSize() else Dimension(0,0)
		revalidate()
		minimap.rebuildDataAndImage()
	}

	fun updateScrollState(visibleArea: Rectangle? = null, visibleChange: Boolean = true) = scrollState.run {
		syncAdditionalPageAtBottom()
		val visible = visibleArea ?: editor.scrollingModel.visibleArea
		val availableHeight = getAvailablePaintHeight(visible.height)
		val repaint = computeDimensions(visible, availableHeight, visibleChange)
		recomputeVisible(visible, availableHeight)
		return@run repaint
	}

	private fun syncAdditionalPageAtBottom() {
		if (editor.isDisposed) return
		if (config.editorSize == EditorSizeEnum.Fill) {
			if (additionalPageAtBottomBeforeFill == null) {
				additionalPageAtBottomBeforeFill = editor.settings.isAdditionalPageAtBottom
			}
			// Fill 需要保留底部空白滚动区，视口框才能与编辑器和原生滚动条同步。
			if (!editor.settings.isAdditionalPageAtBottom) {
				editor.settings.isAdditionalPageAtBottom = true
			}
		} else {
			restoreAdditionalPageAtBottom()
		}
	}

	private fun restoreAdditionalPageAtBottom() {
		val previousValue = additionalPageAtBottomBeforeFill ?: return
		additionalPageAtBottomBeforeFill = null
		if (!editor.isDisposed && editor.settings.isAdditionalPageAtBottom != previousValue) {
			editor.settings.isAdditionalPageAtBottom = previousValue
		}
	}

	fun checkVisible() = !isReleased && !editor.isDisposed && (config.hoveringToShowScrollBar || isVisible)

	fun getPlaceIndex() = editor.getUserData(CURRENT_GLANCE_PLACE_INDEX) ?: PlaceIndex.Right

	fun isInSplitter() = if(editor.editorKind == EditorKind.MAIN_EDITOR){
		(SwingUtilities.getAncestorOfClass(EditorsSplitters::class.java, editor.component) as? EditorsSplitters)?.currentWindow?.run { inSplitter() } == true
	}else false

	fun lineCount() = editor.visibleLineCount

	fun setLineCount() {
		lineCount = lineCount()
	}

	fun changeOriginScrollBarWidth(control: Boolean = true) {
		if (config.hideOriginalScrollBar && control && (!isDefaultDisable || isVisible)) {
			myVcsPanel?.apply { isVisible = true }
			editor.scrollPane.verticalScrollBar.apply { preferredSize = Dimension(0, preferredSize.height) }
		} else {
			myVcsPanel?.apply { isVisible = false }
			editor.scrollPane.verticalScrollBar.apply { preferredSize = Dimension(originalScrollbarWidth, preferredSize.height) }
		}
	}

	fun getMyRenderVisualLine(y: Int) = minimap.getMyRenderVisualLine(y)

	fun getVisibleRangeOffset(): Range<Int> {
		var startOffset = 0
		var endOffset = editor.document.textLength
		if (scrollState.visibleStart > 0) {
			val offset = editor.visualLineStartOffset(fitLineToEditor(editor, getMyRenderVisualLine(scrollState.visibleStart) - 1))
			startOffset = if (offset > 0) offset else 0
		}
		if (scrollState.visibleEnd > 0) {
			val offset = editor.visualLineStartOffset(fitLineToEditor(editor, getMyRenderVisualLine(scrollState.visibleEnd) + 1))
			endOffset = if (offset < endOffset) offset else endOffset
		}
		return Range(startOffset, endOffset)
	}

	fun RangeHighlighterEx.getMarkupColor() = getErrorStripeMarkColor(editor.colorsScheme) ?:
	(if (editor.editorKind == EditorKind.CONSOLE && textAttributesKey != CodeInsightColors.HYPERLINK_ATTRIBUTES) {
		val attributes = getTextAttributes(editor.colorsScheme)
		attributes?.foregroundColor ?: attributes?.backgroundColor
	} else null)

	fun Graphics2D.paintVcs(rangeOffset: Range<Int>,width:Int) {
		if(config.showVcsHighlight.not()) return
		composite = if (config.hideOriginalScrollBar) srcOver else srcOver0_4
		val highlights = mutableListOf<VcsHighlightSnapshot>()
		editor.filteredDocumentMarkupModel.processRangeHighlightersOverlappingWith(rangeOffset.from, rangeOffset.to) {
			if (it.isThinErrorStripeMark) it.getErrorStripeMarkColor(editor.colorsScheme)?.let { color ->
				highlights.add(VcsHighlightSnapshot(it.startOffset, it.endOffset, color))
			}
			return@processRangeHighlightersOverlappingWith true
		}
		for ((startOffset, endOffset, color1) in highlights) {
			val start = editor.offsetToVisualLine(startOffset)
			val end = editor.offsetToVisualLine(endOffset)
			val documentLine = minimap.getMyRenderLine(start, end)
			val sY = start * scrollState.pixelsPerLine + documentLine.first - scrollState.visibleStart
			val eY = end * scrollState.pixelsPerLine + documentLine.second - scrollState.visibleStart
			if (sY >= 0 || eY >= 0) {
				color = color1
				val height = scrollState.getRenderHeight()
				if (sY == eY) {
					fillRect(0, sY.toInt(), width, height)
				} else {
					fillRect(0, sY.toInt(), width, height)
					if (eY + height != sY) fillRect(0, (sY + height).toInt(), width, (eY - sY - height).toInt())
					fillRect(0, eY.toInt(), width, height)
				}
			}
		}
	}

	private fun Graphics2D.paintSelection(existLine: MutableSet<Int>) {
		val renderWidth = getLogicalWidth()
		for ((index, startByte) in editor.selectionModel.blockSelectionStarts.withIndex()) {
			val endByte = editor.selectionModel.blockSelectionEnds[index]
			val start = editor.offsetToVisualPosition(startByte)
			val end = editor.offsetToVisualPosition(endByte,false,true)
			val documentLine = minimap.getMyRenderLine(start.line, end.line)

			val sX = start.column
			val sY = start.line * scrollState.pixelsPerLine + documentLine.first - scrollState.visibleStart
			val eX = end.column
			val eY = end.line * scrollState.pixelsPerLine + documentLine.second - scrollState.visibleStart
			if (sY >= 0 || eY >= 0) {
				setGraphics2DInfo(srcOver, editor.colorsScheme.getColor(EditorColors.SELECTION_BACKGROUND_COLOR))
				val height = scrollState.getRenderHeight()
				// Single line is real easy
				if (start.line == end.line) {
					fillRect(sX, sY.toInt(), eX - sX, height)
				} else {
					// Draw the line leading in
					fillRect(sX, sY.toInt(), renderWidth - sX, height)
					// Then the line at the end
					fillRect(0, eY.toInt(), eX, height)
					if (eY + height != sY) {
						// And if there is anything in between, fill it in
						fillRect(0, (sY + height).toInt(), renderWidth, (eY - sY - height).toInt())
					}
				}
				existLine.addAll(start.line..end.line)
			}
		}
	}

	private fun Graphics2D.paintCaretPosition() {
		val renderWidth = getLogicalWidth()
		setGraphics2DInfo(srcOver, editor.colorsScheme.getColor(EditorColors.SELECTION_BACKGROUND_COLOR))
		editor.caretModel.allCarets.forEach {
			val line = it.visualPosition.line
			val documentLine = minimap.getMyRenderLine(line, line)
			val start = line * scrollState.pixelsPerLine + documentLine.second - scrollState.visibleStart
			if (start >= 0) fillRect(0, start.toInt(), renderWidth, scrollState.getRenderHeight())
		}
	}

	private fun Graphics2D.paintEditorFilterMarkupModel(rangeOffset: Range<Int>,existLine: MutableSet<Int>) {
		val highlights = mutableListOf<RangeHighlightColor>()
		editor.filteredDocumentMarkupModel.processRangeHighlightersOverlappingWith(rangeOffset.from, rangeOffset.to) {
			if(markState.contains(it) || it.isThinErrorStripeMark || it.layer < HighlighterLayer.CARET_ROW) {
				return@processRangeHighlightersOverlappingWith true
			}
			it.getErrorStripeMarkColor(editor.colorsScheme)?.let { color ->
				highlights.add(RangeHighlightColor(
					it.startOffset,
					it.endOffset,
					color,
					config.showErrorStripesFullLineHighlight &&
						(config.hideOriginalScrollBar || HighlightInfo.fromRangeHighlighter(it) == null),
					it.targetArea == HighlighterTargetArea.EXACT_RANGE
				))
			}
			return@processRangeHighlightersOverlappingWith true
		}
		for (highlight in highlights) {
			drawMarkupLine(highlight.reserveFullLine(existLine))
		}
	}

	private fun Graphics2D.paintEditorMarkupModel(rangeOffset: Range<Int>,existLine: MutableSet<Int>) {
		val maxLayerByRange = hashMapOf<Pair<Int, Int>, Int>()
		val highlights = mutableListOf<RangeHighlightColor>()
		editor.markupModel.processRangeHighlightersOverlappingWith(rangeOffset.from, rangeOffset.to) {
			it.getMarkupColor()?.let { color ->
				val key = it.startOffset to it.endOffset
				val previousLayer = maxLayerByRange[key]
				if (previousLayer == null || previousLayer < it.layer) {
					highlights.add(RangeHighlightColor(
						it.startOffset,
						it.endOffset,
						color,
						config.showOtherFullLineHighlight,
						it.targetArea == HighlighterTargetArea.EXACT_RANGE
					))
					maxLayerByRange[key] = it.layer
				}
			}
			return@processRangeHighlightersOverlappingWith true
		}
		for (highlight in highlights) {
			drawMarkupLine(highlight.reserveFullLine(existLine))
		}
	}

	private fun Graphics2D.drawMarkupLine(it: RangeHighlightColor) {
		val renderWidth = getLogicalWidth()
		val start = it.startVis
		val end = it.endVis
		val documentLine = minimap.getMyRenderLine(start.line, end.line)
		var sX = if (start.column > renderWidth - MIN_GAP) renderWidth - MIN_GAP else start.column
		val sY = start.line * scrollState.pixelsPerLine + documentLine.first - scrollState.visibleStart
		var eX = if (end.column > renderWidth - MIN_GAP) renderWidth else end.column
		val eY = end.line * scrollState.pixelsPerLine + documentLine.second - scrollState.visibleStart
		if (sY >= 0 || eY >= 0) {
			setGraphics2DInfo(if (it.fullLine && it.fullLineWithActualHighlight) srcOver0_6 else srcOver, it.color)
			val collapsed = editor.foldingModel.getCollapsedRegionAtOffset(it.startOffset)
			if (sY == eY && collapsed == null) {
				if (it.fullLineWithActualHighlight && eX - sX < MIN_GAP) {
					if(eX == renderWidth) sX = renderWidth - MIN_GAP
					else eX += MIN_GAP - (eX - sX)
				}
				drawMarkOneLine(it, sY.toInt(), sX, eX)
			} else if (collapsed != null) {
				val startVis = editor.offsetToVisualPosition(collapsed.startOffset)
				val endVis = editor.offsetToVisualPosition(collapsed.endOffset,false,true)
				drawMarkOneLine(it, sY.toInt(), startVis.column, endVis.column)
			} else {
				val height = scrollState.getRenderHeight()
				fillRect(if (it.fullLine) 0 else sX, sY.toInt(), if (it.fullLine) renderWidth else renderWidth - sX, height)
				if (eY + height != sY) fillRect(0, (sY + scrollState.pixelsPerLine).toInt(), renderWidth, (eY - sY - scrollState.pixelsPerLine).toInt())
				fillRect(0, eY.toInt(), if (it.fullLine) renderWidth else eX, height)
			}
		}
	}

	private fun Graphics2D.drawMarkOneLine(it: RangeHighlightColor, sY: Int, sX: Int, eX: Int) {
		val renderWidth = getLogicalWidth()
		val height = scrollState.getRenderHeight()
		if (it.fullLine && it.fullLineWithActualHighlight) {
			fillRect(0, sY, renderWidth, height)
			setGraphics2DInfo(srcOver, it.color.brighter())
			fillRect(sX, sY, eX - sX, height)
		} else if (it.fullLine) {
			fillRect(0, sY, renderWidth, height)
		} else {
			fillRect(sX, sY, eX - sX, height)
		}
	}

	private fun Graphics2D.setGraphics2DInfo(al: AlphaComposite, col: Color?) {
		composite = al
		color = col
	}

	fun getLogicalWidth(): Int{
		val curWidth = editor.editorKind.getWidth()
		return if (config.autoCalWidthInSplitterMode && isInSplitter()) {
			val calWidth = editor.component.width / 12
			if (calWidth < curWidth) {
				if (calWidth < 15) 15 else calWidth
			} else curWidth
		} else curWidth
	}

	fun getPixScale() = if (config.enableHiDpi) scaleContext.getScale(DerivedScaleType.PIX_SCALE) else 1.0

	fun getAvailablePaintHeight(componentHeight: Int): Int {
		val pixScale = getPixScale()
		return if (pixScale > 0) (componentHeight / pixScale).toInt().coerceAtLeast(0)
		else componentHeight.coerceAtLeast(0)
	}

	fun getConfigSize(): Dimension{
		// 绘制坐标会按 HiDPI 放大，组件占位必须同步放大，避免右侧内容被边界裁剪。
		return Dimension(toRasterSize(getLogicalWidth(), getPixScale()), 0)
	}

	override fun paintComponent(gfx: Graphics) {
		super.paintComponent(gfx)
		if(isReleased || editor.isDisposed) return
		val graphics = gfx.create() as Graphics2D
		try {
			with(graphics){
				val pixScale = getPixScale()
				val renderWidth = getLogicalWidth()
				scale(pixScale, pixScale)
				if(hideScrollBarListener.isNotRunning()) {
					paintSomething()
				}
				minimap.getImageOrUpdate()?.let {
					composite = srcOver0_8
					setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
					// 拖拽调整宽度时，缓存图像可能还是旧宽度，保持源图和目标宽度同步，避免横向拉伸。
					val imagePaintWidth = min(renderWidth, fromRasterSize(it.width, pixScale))
					val imagePaintRasterWidth = min(it.width, toRasterSize(imagePaintWidth, pixScale))
					val sourceStartY = toRasterCoordinate(scrollState.visibleStart, pixScale)
					val sourceEndY = min(it.height, toRasterCoordinate(scrollState.visibleEnd, pixScale))
					drawImage(it, 0, 0, imagePaintWidth, scrollState.drawHeight,
						0, sourceStartY, imagePaintRasterWidth, sourceEndY, null)
				}
				scrollbar.paint(this)
			}
		} finally {
			graphics.dispose()
		}
	}

	private fun Graphics2D.paintSomething() {
		val rangeOffset = getVisibleRangeOffset()
		if (!config.hideOriginalScrollBar) paintVcs(rangeOffset,getLogicalWidth())
		val existLine by lazy((LazyThreadSafetyMode.NONE)) { mutableSetOf<Int>() }
		if (editor.selectionModel.hasSelection()) paintSelection(existLine)
		else paintCaretPosition()
		if(config.showFilterMarkupHighlight) paintEditorFilterMarkupModel(rangeOffset,existLine)
		if(config.showMarkupHighlight) paintEditorMarkupModel(rangeOffset,existLine)
	}

	override fun dispose() {
		if(isReleased) return
		isReleased = true
		restoreAdditionalPageAtBottom()
		editor.putUserData(CURRENT_GLANCE, null)
		editor.putUserData(CURRENT_GLANCE_PLACE_INDEX, null)
		editor.component.remove(this.parent)
		hideScrollBarListener.dispose()
		scrollbar.clear()
		markState.clear()
	}

	private inner class RangeHighlightColor(val startOffset: Int, val endOffset: Int, val color: Color, val fullLine: Boolean, val fullLineWithActualHighlight: Boolean) {
		fun reserveFullLine(existLine: MutableSet<Int>): RangeHighlightColor {
			if (!fullLine) return this
			val elements = startVis.line..startVis.line
			return if (elements.any { existLine.contains(it) }) {
				RangeHighlightColor(startOffset, endOffset, color, false, fullLineWithActualHighlight)
			} else {
				existLine.addAll(elements)
				this
			}
		}

		val startVis by lazy(LazyThreadSafetyMode.NONE) { editor.offsetToVisualPosition(startOffset) }
		val endVis by lazy(LazyThreadSafetyMode.NONE) { editor.offsetToVisualPosition(endOffset,false,true) }
	}

	private data class VcsHighlightSnapshot(val startOffset: Int, val endOffset: Int, val color: Color)

	companion object {
		const val MIN_GAP = 15
		val CLEAR: AlphaComposite = AlphaComposite.getInstance(AlphaComposite.CLEAR)
		val srcOver0_4: AlphaComposite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.40f)
		val srcOver0_6: AlphaComposite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.60f)
		val srcOver0_8: AlphaComposite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.80f)
		val srcOver: AlphaComposite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER)
		val CURRENT_GLANCE = Key<GlancePanel>("CURRENT_GLANCE")
		val CURRENT_GLANCE_PLACE_INDEX = Key<PlaceIndex>("CURRENT_GLANCE_PLACE_INDEX")

		fun fitLineToEditor(editor: EditorImpl, visualLine: Int): Int {
			val lineCount = editor.visibleLineCount
			var shift = 0
			if (visualLine >= lineCount - 1) {
				val sequence = editor.document.charsSequence
				shift = if (sequence.isEmpty()) 0 else if (sequence[sequence.length - 1] == '\n') 1 else 0
			}
			return max(0, min(lineCount - shift, visualLine))
		}
	}

	enum class PlaceIndex{
		Left,Right
	}
}
