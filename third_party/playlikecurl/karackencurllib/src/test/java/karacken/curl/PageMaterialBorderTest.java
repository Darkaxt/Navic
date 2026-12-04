package karacken.curl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.Test;

/** A leaf whose image runs to its edges (a cased book) needs no paper border at the spine. */
public class PageMaterialBorderTest {
    private static PageMaterial material(int borderWidthPx) {
        return new PageMaterial(
                1L,
                0xFFF5F2EA,
                0xFFE9E3D8,
                0xFFF5F2EA,
                PageMaterial.TRANSPARENT_UNCOVERED_BACKGROUND,
                PageLeafRole.RIGHT,
                new PageDisplayRect(1480, 24, 2900, 1824),
                new PageDisplayRect(0, 0, 2960, 1848),
                null,
                borderWidthPx);
    }

    @Test
    public void aBorderlessLeafIsAllowedAndANegativeBorderIsNot() {
        assertEquals(0, material(0).getFixedBorderWidthPx());
        assertEquals(1, material(1).getFixedBorderWidthPx());
        assertThrows(IllegalArgumentException.class, () -> material(-1));
    }

    @Test
    public void theRendererDrawsNoBorderAndNoInsetForABorderlessLeaf() throws IOException {
        String renderer = new String(
                Files.readAllBytes(Paths.get("src/main/java/karacken/curl/PageRenderer.java")),
                StandardCharsets.UTF_8);
        String border = renderer.substring(renderer.indexOf("private void drawFixedBorder("));
        assertTrue(border.contains("if (widthPx <= 0) {\n            return;\n        }"));
        String inset = renderer.substring(renderer.indexOf("private static PageDisplayRect inset("));
        assertTrue(inset.contains("if (insetPx <= 0"));
    }
}
