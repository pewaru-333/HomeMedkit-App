package ru.application.homemedkit.ui.screens

import androidx.camera.compose.CameraXViewfinder
import androidx.camera.viewfinder.compose.MutableCoordinateTransformer
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import ru.application.homemedkit.utils.camera.CameraConfig
import kotlin.math.min

@Composable
fun CameraPreview(config: CameraConfig, modifier: Modifier = Modifier, onCodeBounds: (Rect?) -> Unit = {}) {
    val currentSurface = config.surfaceRequest

    val coordinateTransformer = remember(currentSurface, ::MutableCoordinateTransformer)
    var viewSize by remember(currentSurface) { mutableStateOf(IntSize.Zero) }

    if (config.isScanning && currentSurface != null) {
        val currentOnCodeBounds by rememberUpdatedState(onCodeBounds)

        LaunchedEffect(config, currentSurface, coordinateTransformer) {
            try {
                snapshotFlow {
                    val transform = coordinateTransformer.transformMatrix
                    val bounds = config.detectedBounds
                    val crop = config.previewCrop
                    val size = viewSize

                    if (bounds == null || crop == null || size.width <= 0 || size.height <= 0) {
                        null
                    } else {
                        val inverse = Matrix(transform.values.copyOf())
                        inverse.invert()

                        (val left, val top, val right, val bottom) = inverse.map(Rect(crop.left + bounds.left * crop.width, crop.top + bounds.top * crop.height, crop.left + bounds.right * crop.width, crop.top + bounds.bottom * crop.height))
                        Rect(left / size.width, top / size.height, right / size.width, bottom / size.height)
                            .intersect(Rect(0f, 0f, 1f, 1f))
                            .takeUnless(Rect::isEmpty)
                    }
                }.collect { currentOnCodeBounds(it) }
            } finally {
                currentOnCodeBounds(null)
            }
        }

        LaunchedEffect(config, currentSurface, coordinateTransformer) {
            try {
                snapshotFlow {
                    val matrix = coordinateTransformer.transformMatrix
                    val crop = config.previewCrop
                    val size = viewSize

                    if (crop == null || size.width <= 0 || size.height <= 0) {
                        null
                    } else {
                        val width = size.width.toFloat()
                        val height = size.height.toFloat()
                        val half = min(width, height) * CameraConfig.SCAN_AREA_FRACTION / 2
                        (val left, val top, val right, val bottom) = matrix.map(Rect(width / 2 - half, height / 2 - half, width / 2 + half, height / 2 + half))

                        Rect((left - crop.left) / crop.width, (top - crop.top) / crop.height, (right - crop.left) / crop.width, (bottom - crop.top) / crop.height)
                            .intersect(Rect(0f, 0f, 1f, 1f))
                            .takeUnless(Rect::isEmpty)
                    }
                }.collect { area ->
                    config.setScanArea(area)
                }
            } finally {
                config.setScanArea(null)
            }
        }
    }

    currentSurface?.let { surface ->
        CameraXViewfinder(
            surfaceRequest = surface,
            coordinateTransformer = coordinateTransformer,
            isPinchToZoomEnabled = true,
            modifier = modifier
                .onSizeChanged { viewSize = it }
                .pointerInput(config, coordinateTransformer) {
                    detectTapGestures(
                        onTap = { offset ->
                            with(coordinateTransformer) {
                                config.tapToFocus(offset.transform())
                            }
                        },
                        onDoubleTap = { _ ->
                            config.setZoom()
                        }
                    )
                }
        )
    }
}