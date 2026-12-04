package karacken.curl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.Test;

/** A turning leaf is drawn over the case instead of being cut at its resting rectangle. */
public class ActiveLeafViewportTest {
    private static float[] perspective() {
        // Column-major, with a w that varies with depth, as a perspective projection has.
        return new float[] {
                1.2f, 0.1f, 0.3f, 0.2f,
                -0.1f, 0.9f, 0.2f, -0.1f,
                0.4f, -0.3f, -1.1f, -1f,
                0.05f, 0.02f, 2.5f, 3f,
        };
    }

    private static float[] clip(float[] m, float x, float y, float z) {
        float[] out = new float[4];
        for (int row = 0; row < 4; row++) {
            out[row] = m[row] * x + m[4 + row] * y + m[8 + row] * z + m[12 + row];
        }
        return out;
    }

    private static float windowX(float[] c, int left, int width) {
        return left + (c[0] / c[3] + 1f) / 2f * width;
    }

    private static float windowY(float[] c, int bottom, int height) {
        return bottom + (c[1] / c[3] + 1f) / 2f * height;
    }

    @Test
    public void aVertexKeepsItsWindowPixelInTheWiderViewport() {
        float[] mvp = perspective();
        float[] widened = new float[16];
        // Right leaf of a spread, inside a case that is 24 px larger on every side.
        PageRenderer.remapViewportMvp(widened, mvp, 1480, 24, 1456, 1800, 0, 0, 2960, 1848);
        float[][] vertices = {{0f, 0f, 0f}, {-1f, 1f, 0.3f}, {1f, -1f, -0.5f}, {0.2f, 1.4f, 0.8f}};
        for (float[] v : vertices) {
            float[] before = clip(mvp, v[0], v[1], v[2]);
            float[] after = clip(widened, v[0], v[1], v[2]);
            assertEquals(windowX(before, 1480, 1456), windowX(after, 0, 2960), 0.01f);
            assertEquals(windowY(before, 24, 1800), windowY(after, 0, 1848), 0.01f);
            assertEquals(before[2] / before[3], after[2] / after[3], 1e-5f);
        }
    }

    @Test
    public void onlyTheTurningLeafLeavesItsRestingRectangle() throws IOException {
        String renderer = new String(
                Files.readAllBytes(Paths.get("src/main/java/karacken/curl/PageRenderer.java")),
                StandardCharsets.UTF_8);
        String drawPage = renderer.substring(renderer.indexOf("private boolean drawPage("));
        assertTrue(drawPage.contains(
                "boolean widened = active && material != null && restingViewport != null;"));
        assertTrue(drawPage.contains("? material.getClippingRect()\n"
                + "                        : inset(material.getDisplayRect(), material.getFixedBorderWidthPx());"));
        assertTrue(drawPage.contains("glUniformMatrix4fv(matrixUniform, 1, false, matrix, 0);"));
    }
}
