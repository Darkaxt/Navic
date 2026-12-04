package karacken.curl;

import android.graphics.Bitmap;
import android.opengl.EGL14;
import android.opengl.EGLContext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.util.Log;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** GLES2 renderer for client-prepared page bitmaps and PlayLikeCurl deformation. */
public final class PageRenderer implements GLSurfaceView.Renderer {
    interface Events {
        void onCapabilitiesAvailable(RenderCapabilities capabilities);

        void onDeckPrepared(long generationId);

        void onDeckReleased(long generationId, DeckReleaseReason reason);

        void onPageOverlayUpdateCompleted(long generationId, boolean applied);

        void onRenderFailure(RenderFailure failure);
    }

    private static final String VERTEX_SHADER =
            "uniform mat4 uMvpMatrix;\n"
                    + "attribute vec3 aPosition;\n"
                    + "attribute vec2 aTextureCoordinate;\n"
                    + "varying vec2 vTextureCoordinate;\n"
                    + "void main() {\n"
                    + "  gl_Position = uMvpMatrix * vec4(aPosition, 1.0);\n"
                    + "  vTextureCoordinate = aTextureCoordinate;\n"
                    + "}\n";

    /**
     * Task 8: how much of a leaf's own text shows, mirrored, on its back (paper show-through).
     */
    static final String REVERSE_TEXT_GHOST = "0.06";

    /**
     * Cut-through leaves: the client marks the pixels where a worn page is cut away with this
     * alpha (out of 255). The turning leaf discards them, so the page underneath shows through the
     * cuts; every other draw restores them to the opaque page colour.
     */
    public static final int CUT_MARK_ALPHA = 0xF0;
    static final String CUT_THRESHOLD = "0.97";

    private static final Set<Bitmap> CUT_MARKED_BITMAPS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    /**
     * Declares that `bitmap` is an opaque page whose only translucent texels are cut marks
     * (CUT_MARK_ALPHA). Page bitmaps must otherwise be opaque; a declared one may carry alpha.
     */
    public static void declareCutMarked(Bitmap bitmap) {
        CUT_MARKED_BITMAPS.add(Objects.requireNonNull(bitmap, "bitmap"));
    }

    static boolean isCutMarked(Bitmap bitmap) {
        return CUT_MARKED_BITMAPS.contains(bitmap);
    }

    private static final String FRAGMENT_SHADER =
            "precision mediump float;\n"
                    + "uniform sampler2D uTexture;\n"
                    + "uniform sampler2D uOverlayTexture;\n"
                    + "uniform float uHasOverlay;\n"
                    + "uniform sampler2D uPlateTexture;\n"
                    + "uniform float uHasPlate;\n"
                    + "uniform float uOverlayFlow;\n"
                    + "uniform vec4 uOverlayFlowColor;\n"
                    + "uniform float uOverlayFlowHead;\n"
                    + "uniform float uOverlayMultiply;\n"
                    + "uniform float uIsFiller;\n"
                    + "uniform vec4 uFillerColor;\n"
                    + "uniform vec4 uReversePaperColor;\n"
                    + "uniform float uReverseMaterialMix;\n"
                    + "uniform sampler2D uReverseTexture;\n"
                    + "uniform float uHasReverse;\n"
                    + "uniform float uHingeAngle;\n"
                    + "uniform float uHingeFlex;\n"
                    + "uniform float uHingeShade;\n"
                    + "uniform float uHingeMirrored;\n"
                    + "uniform float uCutThrough;\n"
                    + "varying vec2 vTextureCoordinate;\n"
                    // A cut-marked texel (CUT_MARK_ALPHA) back to the opaque page colour.
                    + "vec4 cutOpaque(vec4 c) {\n"
                    + "  return (c.a > 0.9 && c.a < 1.0) ? vec4(c.rgb / c.a, 1.0) : c;\n"
                    + "}\n"
                    + "void main() {\n"
                    + "  vec4 frontColor;\n"
                    + "  if (uIsFiller > 0.5) {\n"
                    + "    frontColor = uFillerColor;\n"
                    + "  } else {\n"
                    + "    vec4 base = texture2D(uTexture, vTextureCoordinate);\n"
                    + "    if (uCutThrough > 0.5 && base.a < " + CUT_THRESHOLD + ") discard;\n"
                    + "    base = cutOpaque(base);\n"
                    + "    vec4 plate = texture2D(uPlateTexture, vTextureCoordinate);\n"
                    + "    base = mix(base, plate + base * (1.0 - plate.a), uHasPlate);\n"
                    + "    vec4 overlay = texture2D(uOverlayTexture, vTextureCoordinate);\n"
                    + "    if (uOverlayFlow > 0.5) {\n"
                    + "      float order = overlay.r / max(overlay.a, 0.001);\n"
                    + "      float shown = clamp((uOverlayFlowHead + 0.04 - order) / 0.04, 0.0, 1.0);\n"
                    + "      overlay = uOverlayFlowColor * (overlay.a * shown);\n"
                    + "    }\n"
                    + "    vec4 covered = overlay + base * (1.0 - overlay.a);\n"
                    // Premultiplied multiply: tints the paper like ink and leaves the text dark.
                    + "    vec4 multiplied = vec4(overlay.rgb * (1.0 - base.a)"
                    + " + base.rgb * (1.0 - overlay.a) + overlay.rgb * base.rgb,"
                    + " overlay.a + base.a * (1.0 - overlay.a));\n"
                    + "    frontColor = mix(base, mix(covered, multiplied, uOverlayMultiply), uHasOverlay);\n"
                    + "  }\n"
                    + "  float hingeS = mix(vTextureCoordinate.x, 1.0 - vTextureCoordinate.x, uHingeMirrored);\n"
                    + "  float hingeSlope = clamp(uHingeAngle + uHingeFlex * (hingeS * hingeS - 0.33333), 0.0, 1.5708);\n"
                    + "  float hingeSin = sin(hingeSlope);\n"
                    + "  frontColor.rgb *= 1.0 - uHingeShade * hingeSin * hingeSin;\n"
                    + "  vec4 reverseColor = uReversePaperColor;\n"
                    + "  if (uHasReverse > 0.5) {\n"
                    + "    vec2 back = vec2(1.0 - vTextureCoordinate.x, vTextureCoordinate.y);\n"
                    + "    reverseColor = mix(cutOpaque(texture2D(uReverseTexture, back)),"
                    + " cutOpaque(texture2D(uTexture, back)), " + REVERSE_TEXT_GHOST + ");\n"
                    + "  }\n"
                    + "  gl_FragColor = mix(frontColor, reverseColor, uReverseMaterialMix);\n"
                    + "}\n";

    // The book's case behind the leaves (decks whose uncovered background is transparent).
    private static final String BACKDROP_VERTEX_SHADER =
            "attribute vec2 aPosition;\n"
                    + "attribute vec2 aTextureCoordinate;\n"
                    + "varying vec2 vTextureCoordinate;\n"
                    + "void main() {\n"
                    + "  gl_Position = vec4(aPosition, 0.0, 1.0);\n"
                    + "  vTextureCoordinate = aTextureCoordinate;\n"
                    + "}\n";

    private static final String BACKDROP_FRAGMENT_SHADER =
            "precision mediump float;\n"
                    + "uniform sampler2D uTexture;\n"
                    + "varying vec2 vTextureCoordinate;\n"
                    + "void main() {\n"
                    + "  gl_FragColor = texture2D(uTexture, vTextureCoordinate);\n"
                    + "}\n";

    private static final String SHADOW_VERTEX_SHADER =
            "uniform mat4 uMvpMatrix;\n"
                    + "attribute vec3 aPosition;\n"
                    + "attribute float aGradient;\n"
                    + "varying float vGradient;\n"
                    + "void main() {\n"
                    + "  gl_Position = uMvpMatrix * vec4(aPosition, 1.0);\n"
                    + "  vGradient = aGradient;\n"
                    + "}\n";

    private static final String SHADOW_FRAGMENT_SHADER =
            "precision mediump float;\n"
                    + "uniform float uOpacity;\n"
                    + "varying float vGradient;\n"
                    + "void main() {\n"
                    + "  float falloff = 1.0 - smoothstep(0.0, 1.0, vGradient);\n"
                    + "  gl_FragColor = vec4(0.0, 0.0, 0.0, uOpacity * falloff);\n"
                    + "}\n";

    private static final short[] SHADOW_INDICES = {0, 1, 2, 2, 1, 3};
    private static final long DEFAULT_GPU_BUDGET_BYTES = 128L * 1024L * 1024L;

    private final Events events;
    private final GpuMesh leftMesh = new GpuMesh(PageRole.LEFT);
    private final GpuMesh frontMesh = new GpuMesh(PageRole.FRONT);
    private final GpuMesh mirroredLeftMesh = new GpuMesh(PageRole.LEFT, true);
    private final GpuMesh mirroredFrontMesh = new GpuMesh(PageRole.FRONT, true);
    private final GpuMesh rightMesh = new GpuMesh(PageRole.RIGHT);
    private final GpuMesh mirroredRightMesh = new GpuMesh(PageRole.RIGHT, true);
    /** Spread leaves hinged at the spine: a turning page folds up instead of sliding into it. */
    private final GpuMesh hingedMesh = new GpuMesh(PageRole.FRONT, false, true);
    private final GpuMesh mirroredHingedMesh = new GpuMesh(PageRole.FRONT, true, true);
    private final Map<String, GpuTexture> textureCache = new LinkedHashMap<>();
    private final PageOverlayReplacementStore<String, DynamicPageOverlayTexture>
            dynamicPageOverlays = new PageOverlayReplacementStore<>(
                    DynamicPageOverlayTexture::dispose);
    private final AtomicLong dynamicPageOverlayEpoch = new AtomicLong();
    private final PageState flatState = new PageState(
            PageRole.RIGHT, PlayLikeCurlModel.RIGHT_DEPTH, PlayLikeCurlModel.GRID, 0);
    private final PageState turningState = new PageState(
            PageRole.FRONT, PlayLikeCurlModel.FRONT_DEPTH, PlayLikeCurlModel.GRID, 0);
    private final PageState incomingState = new PageState(
            PageRole.LEFT,
            PlayLikeCurlModel.LEFT_DEPTH,
            PlayLikeCurlModel.RIGHT_ENDPOINT_POSITION,
            0);
    private final float[] projectionMatrix = new float[16];
    private final float[] modelMatrix = new float[16];
    private final float[] mvpMatrix = new float[16];
    private final float[] widenedMvpMatrix = new float[16];
    /** The rectangle the last configureDisplayViewport call mapped the page projection onto. */
    private PageDisplayRect configuredViewportRect;
    private final FloatBuffer shadowPositionBuffer = directFloatBuffer(12);
    private final FloatBuffer shadowGradientBuffer = directFloatBuffer(4);
    private final ShortBuffer shadowIndexBuffer = directShortBuffer(SHADOW_INDICES.length);

    private PlayLikeCurlModel portraitModel;
    private LandscapeSpreadModel landscapeSpreadModel;
    private PageDeck<Bitmap> activeDeck;
    private PageDeck<Bitmap> replacementDeck;
    private PageImage<Bitmap> portraitLeftResource;
    private PageImage<Bitmap> portraitFrontResource;
    private PageImage<Bitmap> portraitRightResource;
    private PageImage<Bitmap> spreadPreviousLeftResource;
    private PageImage<Bitmap> spreadPreviousRightResource;
    private PageImage<Bitmap> spreadCurrentLeftResource;
    private PageImage<Bitmap> spreadCurrentRightResource;
    private PageImage<Bitmap> spreadNextLeftResource;
    private PageImage<Bitmap> spreadNextRightResource;
    private int viewportWidth = 1;
    private int viewportHeight = 1;
    private int program;
    private int positionAttribute;
    private int textureCoordinateAttribute;
    private int matrixUniform;
    private int textureUniform;
    private int overlayTextureUniform;
    private int hasOverlayUniform;
    private int plateTextureUniform = -1;
    private int hasPlateUniform = -1;
    // GL thread: colour stills of living plates on the active deck's current page(s).
    /** Pages whose living plate recording is kept for turning back to them. */
    static final int MAX_PAGE_PLATES = 8;
    private final Map<String, PlateTexture> pagePlates = new LinkedHashMap<>();
    /** Pages whose reverse paper (paper and marks without text) is kept for the curl's back. */
    static final int MAX_PAGE_REVERSES = 6;
    private final Map<String, PlateTexture> pageReverses = new LinkedHashMap<>();
    private int reverseTextureUniform = -1;
    /** The case behind the leaves: kept as a bitmap so a new GL context can upload it again. */
    private Bitmap caseBackdropBitmap;
    private PlateTexture caseBackdrop;
    private int backdropProgram;
    private int backdropPositionAttribute = -1;
    private int backdropTextureCoordinateAttribute = -1;
    private int backdropTextureUniform = -1;
    private final FloatBuffer backdropQuad = ByteBuffer.allocateDirect(16 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer();
    private int hasReverseUniform = -1;
    private int overlayFlowUniform;
    private int overlayFlowColorUniform;
    private int overlayFlowHeadUniform;
    private int overlayMultiplyUniform;
    // Flow-mask mode for dynamic overlays: red/alpha encodes reading order (0 = already read),
    // the head uniform reveals the current word progressively. GL thread only.
    private boolean overlayFlowEnabled;
    private int overlayFlowColorArgb;
    private boolean overlayFlowMultiply;
    private long overlayFlowBoundaryGeneration = -1L;
    private float overlayFlowHead = 1f;
    private int isFillerUniform;
    private int fillerColorUniform;
    private int reversePaperColorUniform;
    private int reverseMaterialMixUniform;
    private int hingeAngleUniform;
    private int hingeFlexUniform;
    private int hingeShadeUniform;
    private int hingeMirroredUniform;
    private int cutThroughUniform;
    private int shadowProgram;
    private int shadowPositionAttribute;
    private int shadowGradientAttribute;
    private int shadowMatrixUniform;
    private int shadowOpacityUniform;
    private int maxTextureSize;
    private long gpuBudgetBytes = DEFAULT_GPU_BUDGET_BYTES;
    private volatile ReadingDirection readingDirection = ReadingDirection.LEFT_TO_RIGHT;
    private long appliedPageOverlayEpoch;
    private boolean glReady;
    private boolean disposed;
    // GLSurfaceView runs queued events while paused or surfaceless, when no EGL context is current
    // (a preserved context is unbound on pause). GL calls then silently no-op: deletes orphan the
    // texture inside the preserved context and uploads yield texture id 0. Deletes are deferred to
    // the next frame with a current context and decks uploaded there instead.
    private final List<Integer> orphanedTextureIds = new ArrayList<>();
    private boolean deckUploadPending;
    private static final AtomicLong contextlessGlOperations = new AtomicLong();

    private static boolean glContextCurrent() {
        EGLContext current = EGL14.eglGetCurrentContext();
        return current != null && !current.equals(EGL14.EGL_NO_CONTEXT);
    }

    private static void noteContextlessGlOperation(String kind) {
        long count = contextlessGlOperations.incrementAndGet();
        Log.w("PlayLikeCurlGl", "GL op without current context kind=" + kind + " n=" + count);
    }

    private void drainOrphanedTextures() {
        if (orphanedTextureIds.isEmpty()) {
            return;
        }
        int[] ids = new int[orphanedTextureIds.size()];
        for (int index = 0; index < ids.length; index++) {
            ids[index] = orphanedTextureIds.get(index);
        }
        orphanedTextureIds.clear();
        GLES20.glDeleteTextures(ids.length, ids, 0);
    }

    PageRenderer(Events events) {
        this.events = events;
    }

    void setReadingDirection(ReadingDirection readingDirection) {
        this.readingDirection = Objects.requireNonNull(readingDirection, "readingDirection");
    }

    static boolean turnsPhysicalRightLeaf(
            ReadingDirection readingDirection,
            PageChange pageChange) {
        Objects.requireNonNull(readingDirection, "readingDirection");
        if (pageChange != PageChange.PREVIOUS && pageChange != PageChange.NEXT) {
            throw new IllegalArgumentException("A physical turning leaf requires PREVIOUS or NEXT");
        }
        boolean logicalNext = pageChange == PageChange.NEXT;
        return readingDirection == ReadingDirection.LEFT_TO_RIGHT
                ? logicalNext
                : !logicalNext;
    }

    void prepareDeck(PageDeck<Bitmap> deck, boolean activateWhenPrepared) {
        if (disposed) {
            reportFailure(
                    deck.getGenerationId(),
                    false,
                    RenderFailureReason.DISPOSED,
                    "Renderer is disposed",
                    null);
            events.onDeckReleased(deck.getGenerationId(), DeckReleaseReason.FAILED);
            return;
        }
        boolean retained = false;
        try {
            validateDeck(deck);
            PageDeck<Bitmap> prospectiveActive =
                    activateWhenPrepared ? deck : activeDeck;
            PageDeck<Bitmap> prospectivePending =
                    activateWhenPrepared ? null : deck;
            TextureBudget.Result budget = TextureBudget.evaluate(
                    prospectiveActive,
                    prospectivePending,
                    maxTextureSize,
                    gpuBudgetBytes);
            if (budget.getFailureReason() != null) {
                reportBudgetFailure(deck.getGenerationId(), budget);
                events.onDeckReleased(deck.getGenerationId(), DeckReleaseReason.FAILED);
                return;
            }
            if (activateWhenPrepared) {
                activeDeck = deck;
                replacementDeck = null;
                applyActiveDeck(deck);
            } else {
                replacementDeck = deck;
            }
            retained = true;
            retainDeckTextures();
            if (glReady && glContextCurrent()) {
                uploadDeck(deck);
                events.onDeckPrepared(deck.getGenerationId());
            } else if (glReady) {
                noteContextlessGlOperation("upload");
                deckUploadPending = true;
            }
        } catch (RuntimeException exception) {
            reportFailure(
                    deck.getGenerationId(),
                    true,
                    RenderFailureReason.BITMAP,
                    "Could not prepare page deck",
                    exception);
            if (retained) {
                releaseDeck(deck.getGenerationId(), DeckReleaseReason.FAILED);
            } else {
                events.onDeckReleased(deck.getGenerationId(), DeckReleaseReason.FAILED);
            }
        }
    }

    void setGpuBudgetBytes(long gpuBudgetBytes) {
        if (gpuBudgetBytes <= 0) {
            throw new IllegalArgumentException("gpuBudgetBytes must be positive");
        }
        this.gpuBudgetBytes = gpuBudgetBytes;
        publishCapabilities();
    }

    void activateDeck(long generationId) {
        if (disposed) {
            return;
        }
        if (replacementDeck != null && replacementDeck.getGenerationId() == generationId) {
            PageDeck<Bitmap> releasedDeck = activeDeck;
            activeDeck = replacementDeck;
            replacementDeck = null;
            applyActiveDeck(activeDeck);
            retainDeckTextures();
            if (releasedDeck != null
                    && releasedDeck.getGenerationId() != activeDeck.getGenerationId()) {
                events.onDeckReleased(
                        releasedDeck.getGenerationId(),
                        DeckReleaseReason.REPLACED);
            }
        }
    }

    long pageOverlayEpoch() {
        return dynamicPageOverlayEpoch.get();
    }

    void invalidatePageOverlays() {
        dynamicPageOverlayEpoch.incrementAndGet();
    }

    void replacePageOverlays(
            long generationId,
            long expectedOverlayEpoch,
            List<PageOverlayImage<Bitmap>> overlays) {
        boolean applied = false;
        try {
            if (expectedOverlayEpoch != dynamicPageOverlayEpoch.get()
                    || appliedPageOverlayEpoch != expectedOverlayEpoch
                    || disposed
                    || activeDeck == null
                    || activeDeck.getGenerationId() != generationId) {
                recycleOverlayInputs(overlays);
                return;
            }
            if (!hasCompleteOverlayOwnership(generationId, overlays)
                    || !acceptsOverlayBoundary(overlays)) {
                recycleOverlayInputs(overlays);
                return;
            }
            long overlayPeakBytes = Math.addExact(
                    dynamicPageOverlayBytes(),
                    pageOverlayBytes(overlays));
            TextureBudget.Result budget = TextureBudget.evaluate(
                    activeDeck,
                    replacementDeck,
                    maxTextureSize,
                    gpuBudgetBytes,
                    overlayPeakBytes);
            if (budget.getFailureReason() != null) {
                dynamicPageOverlays.clear();
                recycleOverlayInputs(overlays);
                return;
            }
            Map<String, DynamicPageOverlayTexture> replacements = new LinkedHashMap<>();
            try {
                for (PageOverlayImage<Bitmap> overlay : overlays) {
                    PageImage<Bitmap> page = currentPage(overlay.getOrdinal());
                    if (page == null || page.isFiller() || page.hasOverlay()) {
                        throw new IllegalArgumentException(
                                "Overlay target is not a current base page");
                    }
                    DynamicPageOverlayTexture texture = new DynamicPageOverlayTexture(
                            page,
                            overlay);
                    replacements.put(page.identityKey(), texture);
                }
                if (!glContextCurrent()) {
                    noteContextlessGlOperation("overlay-upload");
                    throw new IllegalStateException("No current GL context for overlay upload");
                }
                for (DynamicPageOverlayTexture texture : replacements.values()) {
                    texture.ensureUploaded();
                }
                dynamicPageOverlays.replace(replacements);
                applied = true;
            } catch (RuntimeException | Error failure) {
                for (DynamicPageOverlayTexture texture : replacements.values()) {
                    texture.dispose();
                }
                throw failure;
            }
        } catch (RuntimeException exception) {
            dynamicPageOverlays.clear();
            recycleOverlayInputs(overlays);
        } finally {
            events.onPageOverlayUpdateCompleted(generationId, applied);
        }
    }

    private PageImage<Bitmap> currentPage(int ordinal) {
        if (activeDeck instanceof PortraitPageDeck<?>) {
            PageImage<Bitmap> current = ((PortraitPageDeck<Bitmap>) activeDeck).getCurrent();
            return current.getOrdinal() == ordinal ? current : null;
        }
        if (activeDeck instanceof LandscapePageDeck<?>) {
            LandscapePageDeck<Bitmap> spread = (LandscapePageDeck<Bitmap>) activeDeck;
            if (spread.getCurrentLeft().getOrdinal() == ordinal) {
                return spread.getCurrentLeft();
            }
            if (spread.getCurrentRight().getOrdinal() == ordinal) {
                return spread.getCurrentRight();
            }
        }
        return null;
    }

    private boolean hasCompleteOverlayOwnership(
            long generationId,
            List<PageOverlayImage<Bitmap>> overlays) {
        if (overlays.isEmpty()) {
            return true;
        }
        PageOverlayImage<Bitmap> first = overlays.get(0);
        for (PageOverlayImage<Bitmap> overlay : overlays) {
            PageImage<Bitmap> page = currentPage(overlay.getOrdinal());
            PageMaterial material = page == null ? null : page.getMaterial();
            if (!overlay.hasCompleteOwnership()
                    || overlay.getDeckGenerationId() != generationId
                    || !Objects.equals(
                            first.getDestinationCommitIdentity(),
                            overlay.getDestinationCommitIdentity())
                    || !Objects.equals(first.getReceiptIdentity(), overlay.getReceiptIdentity())
                    || first.getVisualPageOrdinal() != overlay.getVisualPageOrdinal()
                    || first.getAnchorGeneration() != overlay.getAnchorGeneration()
                    || first.getBoundaryGeneration() != overlay.getBoundaryGeneration()
                    || material == null
                    || material.getLeafRole() != overlay.getLeafRole()) {
                return false;
            }
        }
        return true;
    }

    private boolean acceptsOverlayBoundary(List<PageOverlayImage<Bitmap>> overlays) {
        if (overlays.isEmpty()) {
            return true;
        }
        final PageOverlayImage<?>[] retained = {null};
        dynamicPageOverlays.forEach(texture -> {
            if (retained[0] == null) {
                retained[0] = texture.ownership;
            }
        });
        PageOverlayImage<?> previous = retained[0];
        PageOverlayImage<?> requested = overlays.get(0);
        if (previous == null) {
            return true;
        }
        if (previous.getDeckGenerationId() != requested.getDeckGenerationId()
                || !Objects.equals(
                        previous.getDestinationCommitIdentity(),
                        requested.getDestinationCommitIdentity())
                || previous.getVisualPageOrdinal() != requested.getVisualPageOrdinal()) {
            return false;
        }
        if (requested.getAnchorGeneration() < previous.getAnchorGeneration()) {
            return false;
        }
        if (requested.getAnchorGeneration() == previous.getAnchorGeneration()
                && requested.getBoundaryGeneration() < previous.getBoundaryGeneration()) {
            return false;
        }
        return requested.getAnchorGeneration() != previous.getAnchorGeneration()
                || requested.getBoundaryGeneration() != previous.getBoundaryGeneration()
                || Objects.equals(
                        requested.getReceiptIdentity(),
                        previous.getReceiptIdentity());
    }

    private static void recycleOverlayInputs(List<PageOverlayImage<Bitmap>> overlays) {
        for (PageOverlayImage<Bitmap> overlay : overlays) {
            Bitmap bitmap = overlay.getContent();
            if (!bitmap.isRecycled()) {
                bitmap.recycle();
            }
        }
    }

    private long dynamicPageOverlayBytes() {
        long[] total = {0L};
        dynamicPageOverlays.forEach(texture ->
                total[0] = Math.addExact(total[0], texture.gpuBytes()));
        return total[0];
    }

    private static long pageOverlayBytes(
            List<PageOverlayImage<Bitmap>> overlays) {
        long total = 0L;
        for (PageOverlayImage<Bitmap> overlay : overlays) {
            Bitmap bitmap = overlay.getContent();
            total = Math.addExact(total, gpuBytes(bitmap.getWidth(), bitmap.getHeight()));
        }
        return total;
    }

    private static long gpuBytes(int width, int height) {
        return Math.multiplyExact(
                Math.multiplyExact((long) width, (long) height),
                4L);
    }

    PlayLikeCurlModel getPortraitModel() {
        return portraitModel;
    }

    LandscapeSpreadModel getLandscapeSpreadModel() {
        return landscapeSpreadModel;
    }

    void setViewport(int width, int height) {
        viewportWidth = Math.max(width, 1);
        viewportHeight = Math.max(height, 1);
    }

    void releaseDeck(long generationId, DeckReleaseReason reason) {
        boolean released = false;
        if (activeDeck != null && activeDeck.getGenerationId() == generationId) {
            activeDeck = null;
            clearActiveDeck();
            released = true;
        }
        if (replacementDeck != null && replacementDeck.getGenerationId() == generationId) {
            replacementDeck = null;
            released = true;
        }
        retainDeckTextures();
        if (released) {
            events.onDeckReleased(generationId, reason);
        }
    }

    void dispose() {
        if (disposed) {
            return;
        }
        Set<Long> releasedGenerations = new LinkedHashSet<>();
        if (activeDeck != null) {
            releasedGenerations.add(activeDeck.getGenerationId());
        }
        if (replacementDeck != null) {
            releasedGenerations.add(replacementDeck.getGenerationId());
        }

        disposed = true;
        activeDeck = null;
        replacementDeck = null;
        clearActiveDeck();
        DisposalFailure failure = new DisposalFailure();
        failure.capture(dynamicPageOverlays::clear);
        failure.capture(this::clearPagePlates);
        failure.capture(this::clearPageReverses);
        failure.capture(() -> setCaseBackdrop(null));
        glReady = false;

        List<GpuTexture> textures =
                new ArrayList<>(textureCache.values());
        textureCache.clear();
        for (GpuTexture texture : textures) {
            failure.capture(texture::deleteGl);
        }

        failure.capture(leftMesh::dispose);
        failure.capture(frontMesh::dispose);
        failure.capture(mirroredLeftMesh::dispose);
        failure.capture(mirroredFrontMesh::dispose);
        failure.capture(rightMesh::dispose);
        failure.capture(mirroredRightMesh::dispose);
        failure.capture(hingedMesh::dispose);
        failure.capture(mirroredHingedMesh::dispose);

        int retainedProgram = program;
        program = 0;
        if (retainedProgram != 0) {
            failure.capture(() -> GLES20.glDeleteProgram(retainedProgram));
        }
        int retainedBackdropProgram = backdropProgram;
        backdropProgram = 0;
        if (retainedBackdropProgram != 0) {
            failure.capture(() -> GLES20.glDeleteProgram(retainedBackdropProgram));
        }
        int retainedShadowProgram = shadowProgram;
        shadowProgram = 0;
        if (retainedShadowProgram != 0) {
            failure.capture(
                    () -> GLES20.glDeleteProgram(retainedShadowProgram));
        }

        for (long generationId : releasedGenerations) {
            failure.capture(() -> events.onDeckReleased(
                    generationId,
                    DeckReleaseReason.DISPOSED));
        }
        failure.throwIfPresent();
    }

    private static final class DisposalFailure {
        private Throwable first;

        void capture(Runnable action) {
            try {
                action.run();
            } catch (Throwable next) {
                if (first == null) {
                    first = next;
                } else if (next != first) {
                    first.addSuppressed(next);
                }
            }
        }

        void throwIfPresent() {
            if (first == null) {
                return;
            }
            if (first instanceof RuntimeException) {
                throw (RuntimeException) first;
            }
            if (first instanceof Error) {
                throw (Error) first;
            }
            throw new IllegalStateException(
                    "Unexpected checked renderer disposal failure",
                    first);
        }
    }

    int textureCount() {
        return textureCache.size() + dynamicPageOverlays.size();
    }

    int textureLimit() {
        return TextureBudget.maximumTextureSlots();
    }

    /**
     * Drops every client bitmap reference after the GL thread has been paused.
     *
     * <p>This is the terminal fallback for a detached surface whose GL event queue can no longer
     * be relied upon to execute {@link #dispose()}. The EGL context owns any remaining GPU object
     * deletion when the terminal pause destroys that context.
     */
    void abandonClientState() {
        if (disposed) {
            return;
        }
        disposed = true;
        activeDeck = null;
        replacementDeck = null;
        glReady = false;
        clearActiveDeck();
        textureCache.clear();
    }

    @Override
    public void onSurfaceCreated(GL10 ignored, EGLConfig config) {
        if (disposed) {
            return;
        }
        appliedPageOverlayEpoch = dynamicPageOverlayEpoch.get();
        glReady = false;
        dynamicPageOverlays.clear();
        pagePlates.clear();
        pageReverses.clear();
        caseBackdrop = null;
        orphanedTextureIds.clear();
        deckUploadPending = false;
        try {
            backdropProgram = createProgram(BACKDROP_VERTEX_SHADER, BACKDROP_FRAGMENT_SHADER);
            backdropPositionAttribute = GLES20.glGetAttribLocation(backdropProgram, "aPosition");
            backdropTextureCoordinateAttribute =
                    GLES20.glGetAttribLocation(backdropProgram, "aTextureCoordinate");
            backdropTextureUniform = GLES20.glGetUniformLocation(backdropProgram, "uTexture");
            program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER);
            positionAttribute = GLES20.glGetAttribLocation(program, "aPosition");
            textureCoordinateAttribute =
                    GLES20.glGetAttribLocation(program, "aTextureCoordinate");
            matrixUniform = GLES20.glGetUniformLocation(program, "uMvpMatrix");
            textureUniform = GLES20.glGetUniformLocation(program, "uTexture");
            overlayTextureUniform =
                    GLES20.glGetUniformLocation(program, "uOverlayTexture");
            hasOverlayUniform = GLES20.glGetUniformLocation(program, "uHasOverlay");
            plateTextureUniform = GLES20.glGetUniformLocation(program, "uPlateTexture");
            hasPlateUniform = GLES20.glGetUniformLocation(program, "uHasPlate");
            reverseTextureUniform = GLES20.glGetUniformLocation(program, "uReverseTexture");
            hasReverseUniform = GLES20.glGetUniformLocation(program, "uHasReverse");
            overlayFlowUniform = GLES20.glGetUniformLocation(program, "uOverlayFlow");
            overlayFlowColorUniform =
                    GLES20.glGetUniformLocation(program, "uOverlayFlowColor");
            overlayFlowHeadUniform =
                    GLES20.glGetUniformLocation(program, "uOverlayFlowHead");
            overlayMultiplyUniform =
                    GLES20.glGetUniformLocation(program, "uOverlayMultiply");
            isFillerUniform = GLES20.glGetUniformLocation(program, "uIsFiller");
            fillerColorUniform = GLES20.glGetUniformLocation(program, "uFillerColor");
            reversePaperColorUniform =
                    GLES20.glGetUniformLocation(program, "uReversePaperColor");
            reverseMaterialMixUniform =
                    GLES20.glGetUniformLocation(program, "uReverseMaterialMix");
            hingeAngleUniform = GLES20.glGetUniformLocation(program, "uHingeAngle");
            hingeFlexUniform = GLES20.glGetUniformLocation(program, "uHingeFlex");
            hingeShadeUniform = GLES20.glGetUniformLocation(program, "uHingeShade");
            hingeMirroredUniform = GLES20.glGetUniformLocation(program, "uHingeMirrored");
            cutThroughUniform = GLES20.glGetUniformLocation(program, "uCutThrough");
            if (isFillerUniform < 0
                    || fillerColorUniform < 0
                    || reversePaperColorUniform < 0
                    || reverseMaterialMixUniform < 0
                    || hingeAngleUniform < 0
                    || hingeFlexUniform < 0
                    || hingeShadeUniform < 0
                    || hingeMirroredUniform < 0
                    || cutThroughUniform < 0) {
                throw new IllegalStateException("Page material shader uniforms are unavailable");
            }
            shadowProgram = createProgram(SHADOW_VERTEX_SHADER, SHADOW_FRAGMENT_SHADER);
            shadowPositionAttribute =
                    GLES20.glGetAttribLocation(shadowProgram, "aPosition");
            shadowGradientAttribute =
                    GLES20.glGetAttribLocation(shadowProgram, "aGradient");
            shadowMatrixUniform =
                    GLES20.glGetUniformLocation(shadowProgram, "uMvpMatrix");
            shadowOpacityUniform =
                    GLES20.glGetUniformLocation(shadowProgram, "uOpacity");

            GLES20.glClearDepthf(1f);
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
            GLES20.glDepthFunc(GLES20.GL_LEQUAL);
            int[] textureLimits = new int[1];
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, textureLimits, 0);
            if (textureLimits[0] <= 0) {
                throw new IllegalStateException(
                        "GL_MAX_TEXTURE_SIZE was not reported");
            }
            maxTextureSize = textureLimits[0];

            leftMesh.initializeGl();
            frontMesh.initializeGl();
            mirroredLeftMesh.initializeGl();
            mirroredFrontMesh.initializeGl();
            rightMesh.initializeGl();
            mirroredRightMesh.initializeGl();
            hingedMesh.initializeGl();
            mirroredHingedMesh.initializeGl();
            for (GpuTexture texture : textureCache.values()) {
                texture.resetGl();
            }
            dynamicPageOverlays.forEach(DynamicPageOverlayTexture::resetGl);
            glReady = true;
            publishCapabilities();
            rehydrateRetainedDecks();
        } catch (RuntimeException exception) {
            glReady = false;
            reportFailure(
                    activeGeneration(),
                    false,
                    RenderFailureReason.SHADER,
                    "Could not initialize PlayLikeCurl GLES2 renderer",
                    exception);
        }
    }

    @Override
    public void onSurfaceChanged(GL10 ignored, int width, int height) {
        setViewport(width, height);
        GLES20.glViewport(0, 0, viewportWidth, viewportHeight);
    }

    @Override
    public void onDrawFrame(GL10 ignored) {
        drawFrame(ignored);
    }

    boolean drawFrame(GL10 ignored) {
        if (disposed || !glReady) {
            return false;
        }
        drainOrphanedTextures();
        if (deckUploadPending) {
            deckUploadPending = false;
            rehydrateRetainedDecks();
        }
        try {
            GLES20.glViewport(0, 0, viewportWidth, viewportHeight);
            if (activeDeck != null) {
                clearUncoveredBackground(activeDeck.getMaterial());
            } else {
                GLES20.glClearColor(1f, 1f, 1f, 0f);
            }
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
            if (activeDeck == null) {
                return false;
            }
            drawCaseBackdrop(activeDeck.getMaterial());
            GLES20.glUseProgram(program);
            GLES20.glUniform1i(textureUniform, 0);
            GLES20.glUniform1i(overlayTextureUniform, 1);
            if (plateTextureUniform >= 0) {
                GLES20.glUniform1i(plateTextureUniform, 2);
            }
            if (reverseTextureUniform >= 0) {
                GLES20.glUniform1i(reverseTextureUniform, 3);
            }

            if (landscapeSpreadModel != null) {
                return drawLandscapeSpread();
            }
            if (portraitModel != null) {
                return drawPortraitPage();
            }
            return false;
        } catch (RuntimeException exception) {
            reportFailure(
                    activeGeneration(),
                    true,
                    RenderFailureReason.CONTEXT,
                    "Could not render page frame",
                    exception);
            return false;
        }
    }

    /**
     * GL thread: the case behind the leaves, from the spread's own capture. Replaces (and recycles)
     * the previous one; null forgets it. The bitmap is owned here from now on.
     */
    void setCaseBackdrop(Bitmap bitmap) {
        if (caseBackdrop != null) {
            caseBackdrop.deleteGl();
            caseBackdrop = null;
        }
        if (caseBackdropBitmap != null && caseBackdropBitmap != bitmap && !caseBackdropBitmap.isRecycled()) {
            caseBackdropBitmap.recycle();
        }
        caseBackdropBitmap = disposed ? null : bitmap;
        if (disposed && bitmap != null && !bitmap.isRecycled()) {
            bitmap.recycle();
        }
    }

    // Only decks that carry the case (transparent uncovered background) show it; it fills their
    // clipping rectangle, the area the capture covered.
    private void drawCaseBackdrop(PageMaterial material) {
        Bitmap bitmap = caseBackdropBitmap;
        if (material == null || bitmap == null || bitmap.isRecycled() || backdropProgram == 0
                || (material.getUncoveredBackgroundColorArgb() >>> 24) != 0) {
            return;
        }
        if (caseBackdrop == null) {
            PlateTexture texture = new PlateTexture();
            try {
                texture.upload(bitmap);
            } catch (RuntimeException failure) {
                texture.deleteGl();
                Log.w("PlayLikeCurlGl", "Case backdrop upload failed", failure);
                return;
            }
            caseBackdrop = texture;
        }
        PageDisplayRect rect = material.getClippingRect();
        float width = viewportWidth;
        float height = viewportHeight;
        if (width <= 0f || height <= 0f) {
            return;
        }
        float left = rect.getLeftPx() / width * 2f - 1f;
        float right = rect.getRightPx() / width * 2f - 1f;
        float top = 1f - rect.getTopPx() / height * 2f;
        float bottom = 1f - rect.getBottomPx() / height * 2f;
        backdropQuad.clear();
        backdropQuad.put(new float[] {
                left, top, 0f, 0f,
                left, bottom, 0f, 1f,
                right, top, 1f, 0f,
                right, bottom, 1f, 1f});
        GLES20.glUseProgram(backdropProgram);
        // Client-side vertices: a buffer left bound by the previous frame's leaves would turn the
        // pointer below into an offset into that buffer (an out-of-bounds read that killed the
        // emulator's host renderer).
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDepthMask(false);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, caseBackdrop.textureId);
        GLES20.glUniform1i(backdropTextureUniform, 0);
        backdropQuad.position(0);
        GLES20.glVertexAttribPointer(backdropPositionAttribute, 2, GLES20.GL_FLOAT, false, 16, backdropQuad);
        GLES20.glEnableVertexAttribArray(backdropPositionAttribute);
        backdropQuad.position(2);
        GLES20.glVertexAttribPointer(
                backdropTextureCoordinateAttribute, 2, GLES20.GL_FLOAT, false, 16, backdropQuad);
        GLES20.glEnableVertexAttribArray(backdropTextureCoordinateAttribute);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(backdropPositionAttribute);
        GLES20.glDisableVertexAttribArray(backdropTextureCoordinateAttribute);
        GLES20.glDepthMask(true);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
    }

    private void clearUncoveredBackground(PageMaterial material) {
        if (material == null) {
            throw new IllegalArgumentException("Active deck has no presentation material");
        }
        int color = material.getUncoveredBackgroundColorArgb();
        GLES20.glClearColor(
                colorChannel(color, 16),
                colorChannel(color, 8),
                colorChannel(color, 0),
                colorChannel(color, 24));
    }

    private void applyActiveDeck(PageDeck<Bitmap> deck) {
        dynamicPageOverlays.clear();
        if (deck instanceof PortraitPageDeck) {
            PortraitPageDeck<Bitmap> portrait = (PortraitPageDeck<Bitmap>) deck;
            portraitLeftResource = portrait.getPrevious();
            portraitFrontResource = portrait.getCurrent();
            portraitRightResource = portrait.getNext();
            portraitModel = new PlayLikeCurlModel(3, 1);
            landscapeSpreadModel = null;
            clearSpreadResources();
        } else if (deck instanceof LandscapePageDeck) {
            LandscapePageDeck<Bitmap> spread = (LandscapePageDeck<Bitmap>) deck;
            spreadPreviousLeftResource = spread.getPreviousLeft();
            spreadPreviousRightResource = spread.getPreviousRight();
            spreadCurrentLeftResource = spread.getCurrentLeft();
            spreadCurrentRightResource = spread.getCurrentRight();
            spreadNextLeftResource = spread.getNextLeft();
            spreadNextRightResource = spread.getNextRight();
            landscapeSpreadModel = new LandscapeSpreadModel(6, 2);
            portraitModel = null;
            clearPortraitResources();
        } else {
            throw new IllegalArgumentException("Unsupported page deck type");
        }
    }

    private void clearActiveDeck() {
        dynamicPageOverlays.clear();
        portraitModel = null;
        landscapeSpreadModel = null;
        clearPortraitResources();
        clearSpreadResources();
    }

    private void clearPortraitResources() {
        portraitLeftResource = null;
        portraitFrontResource = null;
        portraitRightResource = null;
    }

    private void clearSpreadResources() {
        spreadPreviousLeftResource = null;
        spreadPreviousRightResource = null;
        spreadCurrentLeftResource = null;
        spreadCurrentRightResource = null;
        spreadNextLeftResource = null;
        spreadNextRightResource = null;
    }

    private void validateDeck(PageDeck<Bitmap> deck) {
        if (deck == null) {
            throw new IllegalArgumentException("deck must not be null");
        }
        PageMaterial deckMaterial = deck.getMaterial();
        if (deckMaterial == null || deckMaterial.getGenerationId() != deck.getGenerationId()) {
            throw new IllegalArgumentException("Deck presentation material is incomplete");
        }
        for (PageImage<Bitmap> page : deck.getPages()) {
            PageMaterial material = page.getMaterial();
            if (material == null
                    || material.getGenerationId() != deck.getGenerationId()
                    || !material.hasSameDeckMaterialIdentity(deckMaterial)
                    || !page.hasExplicitDisplayRect()
                    || !material.getDisplayRect().equals(page.getDisplayRect())) {
                throw new IllegalArgumentException(
                        "Page presentation material does not match the deck");
            }
            if (page.isFiller()) {
                if (page.getWidthPx() <= 0 || page.getHeightPx() <= 0) {
                    throw new IllegalArgumentException("Filler dimensions must be positive");
                }
                if (page.hasOverlay()) {
                    throw new IllegalArgumentException("Filler pages cannot have overlays");
                }
                if ((page.getFillerColorArgb() >>> 24) != 0xFF) {
                    throw new IllegalArgumentException("Filler color must be fully opaque ARGB");
                }
                continue;
            }
            Bitmap bitmap = page.getContent();
            if (bitmap.isRecycled()) {
                throw new IllegalArgumentException(
                        "Bitmap is recycled for " + page.getLogicalPageId());
            }
            if (bitmap.getWidth() != page.getWidthPx()
                    || bitmap.getHeight() != page.getHeightPx()) {
                throw new IllegalArgumentException(
                        "Bitmap dimensions differ from PageImage metadata for "
                                + page.getLogicalPageId());
            }
            if (bitmap.getConfig() != Bitmap.Config.ARGB_8888) {
                throw new IllegalArgumentException(
                        "Bitmap must use ARGB_8888 for "
                                + page.getLogicalPageId());
            }
            if (bitmap.hasAlpha() && !isCutMarked(bitmap)) {
                throw new IllegalArgumentException(
                        "Bitmap must be composited onto an opaque page background for "
                                + page.getLogicalPageId());
            }
            Bitmap overlay = page.getOverlayContent();
            if (overlay != null) {
                if (overlay.isRecycled()) {
                    throw new IllegalArgumentException(
                            "Overlay bitmap is recycled for " + page.getLogicalPageId());
                }
                if (overlay.getWidth() != page.getWidthPx()
                        || overlay.getHeight() != page.getHeightPx()) {
                    throw new IllegalArgumentException(
                            "Overlay dimensions differ from PageImage metadata for "
                                    + page.getLogicalPageId());
                }
                if (overlay.getConfig() != Bitmap.Config.ARGB_8888) {
                    throw new IllegalArgumentException(
                            "Overlay bitmap must use ARGB_8888 for "
                                    + page.getLogicalPageId());
                }
                if (!overlay.isPremultiplied() || !overlay.hasAlpha()) {
                    throw new IllegalArgumentException(
                            "Overlay bitmap must be premultiplied and retain alpha for "
                                    + page.getLogicalPageId());
                }
            }
        }
    }

    private void publishCapabilities() {
        if (maxTextureSize > 0 && !disposed) {
            events.onCapabilitiesAvailable(
                    new RenderCapabilities(maxTextureSize, gpuBudgetBytes));
        }
    }

    private void reportBudgetFailure(
            long generationId,
            TextureBudget.Result budget) {
        RenderFailureReason reason = budget.getFailureReason();
        String message;
        if (reason == RenderFailureReason.TEXTURE_TOO_LARGE) {
            message = "Page texture exceeds the device texture-size limit";
        } else if (reason == RenderFailureReason.GPU_BUDGET_EXCEEDED) {
            message = "Page decks exceed the configured GPU byte budget";
        } else {
            throw new IllegalArgumentException("Unsupported budget failure " + reason);
        }
        events.onRenderFailure(
                new RenderFailure(
                        generationId,
                        true,
                        reason,
                        message,
                        null,
                        budget.getRequestedWidthPx(),
                        budget.getRequestedHeightPx(),
                        budget.getMaxTextureSize(),
                        budget.getRequiredBytes(),
                        budget.getGpuBudgetBytes()));
    }

    private void uploadDeck(PageDeck<Bitmap> deck) {
        for (PageImage<Bitmap> page : deck.getPages()) {
            if (page.isFiller()) {
                continue;
            }
            GpuTexture texture = textureCache.get(page.identityKey());
            if (texture == null) {
                texture = new GpuTexture(page, false);
                textureCache.put(page.identityKey(), texture);
            }
            texture.ensureUploaded();
            if (page.hasOverlay()) {
                GpuTexture overlay = textureCache.get(page.overlayIdentityKey());
                if (overlay == null) {
                    overlay = new GpuTexture(page, true);
                    textureCache.put(page.overlayIdentityKey(), overlay);
                }
                overlay.ensureUploaded();
            }
        }
    }

    private void rehydrateRetainedDecks() {
        PageDeck<Bitmap> retainedActive = activeDeck;
        if (retainedActive != null) {
            rehydrateDeck(retainedActive, retainedActive, null);
        }
        PageDeck<Bitmap> retainedReplacement = replacementDeck;
        if (retainedReplacement != null) {
            rehydrateDeck(
                    retainedReplacement,
                    activeDeck,
                    retainedReplacement);
        }
    }

    private boolean rehydrateDeck(
            PageDeck<Bitmap> deck,
            PageDeck<Bitmap> prospectiveActive,
            PageDeck<Bitmap> prospectivePending) {
        try {
            validateDeck(deck);
        } catch (RuntimeException exception) {
            reportFailure(
                    deck.getGenerationId(),
                    true,
                    RenderFailureReason.BITMAP,
                    "Retained page bitmap is no longer valid",
                    exception);
            releaseDeck(deck.getGenerationId(), DeckReleaseReason.FAILED);
            return false;
        }

        TextureBudget.Result budget = TextureBudget.evaluate(
                prospectiveActive,
                prospectivePending,
                maxTextureSize,
                gpuBudgetBytes);
        if (budget.getFailureReason() != null) {
            reportBudgetFailure(deck.getGenerationId(), budget);
            releaseDeck(deck.getGenerationId(), DeckReleaseReason.FAILED);
            return false;
        }

        try {
            uploadDeck(deck);
            events.onDeckPrepared(deck.getGenerationId());
            return true;
        } catch (RuntimeException exception) {
            reportFailure(
                    deck.getGenerationId(),
                    true,
                    RenderFailureReason.TEXTURE_UPLOAD,
                    "Could not restore page textures after GL context recreation",
                    exception);
            releaseDeck(deck.getGenerationId(), DeckReleaseReason.FAILED);
            return false;
        }
    }

    private void retainDeckTextures() {
        Set<String> retainedKeys = new LinkedHashSet<>();
        collectDeckKeys(activeDeck, retainedKeys);
        collectDeckKeys(replacementDeck, retainedKeys);
        Iterator<Map.Entry<String, GpuTexture>> iterator =
                textureCache.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, GpuTexture> entry = iterator.next();
            if (!retainedKeys.contains(entry.getKey())) {
                entry.getValue().deleteGl();
                iterator.remove();
            }
        }
        registerDeck(activeDeck);
        registerDeck(replacementDeck);
    }

    private void registerDeck(PageDeck<Bitmap> deck) {
        if (deck == null) {
            return;
        }
        for (PageImage<Bitmap> page : deck.getPages()) {
            if (page.isFiller()) {
                continue;
            }
            textureCache.computeIfAbsent(
                    page.identityKey(),
                    key -> new GpuTexture(page, false));
            if (page.hasOverlay()) {
                textureCache.computeIfAbsent(
                        page.overlayIdentityKey(),
                        key -> new GpuTexture(page, true));
            }
        }
    }

    private static void collectDeckKeys(PageDeck<Bitmap> deck, Set<String> keys) {
        if (deck == null) {
            return;
        }
        for (PageImage<Bitmap> page : deck.getPages()) {
            if (page.isFiller()) {
                continue;
            }
            keys.add(page.identityKey());
            if (page.hasOverlay()) {
                keys.add(page.overlayIdentityKey());
            }
        }
    }

    private boolean drawPortraitPage() {
        PageDisplayRect displayRect = displayRect(portraitFrontResource, fullViewportRect());
        drawFixedPageMaterial(portraitFrontResource);
        configureDisplayViewport(displayRect, PageOrientation.PORTRAIT, 0f);
        int displayWidth = displayRect.getWidthPx();
        int displayHeight = displayRect.getHeightPx();
        boolean rtl = readingDirection == ReadingDirection.RIGHT_TO_LEFT;
        GpuMesh leftPageMesh = rtl ? mirroredLeftMesh : leftMesh;
        GpuMesh frontPageMesh = rtl ? mirroredFrontMesh : frontMesh;
        GpuMesh rightPageMesh = rtl ? mirroredRightMesh : rightMesh;
        boolean rendered = true;
        if (portraitModel.getActivePage() == ActivePage.LEFT) {
            rendered = drawPage(
                    rightPageMesh,
                    portraitRightResource,
                    portraitModel.getRightPage(),
                    false,
                    0f,
                    PageOrientation.PORTRAIT,
                    displayWidth,
                    displayHeight) && rendered;
            rendered = drawPage(
                    frontPageMesh,
                    portraitFrontResource,
                    portraitModel.getFrontPage(),
                    false,
                    0f,
                    PageOrientation.PORTRAIT,
                    displayWidth,
                    displayHeight) && rendered;
            rendered = drawMovingPage(
                    leftPageMesh,
                    portraitLeftResource,
                    portraitModel.getLeftPage(),
                    PageOrientation.PORTRAIT,
                    displayWidth,
                    displayHeight) && rendered;
            return rendered;
        }
        rendered = drawPage(
                leftPageMesh,
                portraitLeftResource,
                portraitModel.getLeftPage(),
                false,
                0f,
                PageOrientation.PORTRAIT,
                displayWidth,
                displayHeight) && rendered;
        rendered = drawPage(
                rightPageMesh,
                portraitRightResource,
                portraitModel.getRightPage(),
                false,
                0f,
                PageOrientation.PORTRAIT,
                displayWidth,
                displayHeight) && rendered;
        rendered = drawMovingPage(
                frontPageMesh,
                portraitFrontResource,
                portraitModel.getFrontPage(),
                PageOrientation.PORTRAIT,
                displayWidth,
                displayHeight) && rendered;
        return rendered;
    }

    private boolean drawLandscapeSpread() {
        preloadSpreadWindow();
        PageDisplayRect leftFallback = leftHalfViewportRect();
        PageDisplayRect rightFallback = rightHalfViewportRect();
        drawFixedPageMaterial(spreadCurrentLeftResource);
        drawFixedPageMaterial(spreadCurrentRightResource);
        LandscapeSpreadTransition transition = landscapeSpreadModel.getTransition();
        boolean rendered = true;

        if (transition.getProgress() == 0f) {
            rendered = drawFlatLeaf(spreadCurrentLeftResource, leftFallback) && rendered;
            rendered = drawFlatLeaf(spreadCurrentRightResource, rightFallback) && rendered;
            return rendered;
        }

        PageChange pageChange = transition.isForward()
                ? PageChange.NEXT
                : PageChange.PREVIOUS;
        PageImage<Bitmap> destinationLeft = transition.isForward()
                ? spreadNextLeftResource
                : spreadPreviousLeftResource;
        PageImage<Bitmap> destinationRight = transition.isForward()
                ? spreadNextRightResource
                : spreadPreviousRightResource;
        boolean physicalRight = turnsPhysicalRightLeaf(readingDirection, pageChange);
        turningState.setCurlPosition(transition.getTurningCurlPosition());
        incomingState.setCurlPosition(transition.getIncomingCurlPosition());
        // The turning leaf and the incoming leaf always lie on opposite halves, so one hinged
        // mesh per orientation serves both.
        hingedMesh.hingeAngle = physicalRight
                ? transition.getTurningHingeAngle()
                : transition.getIncomingHingeAngle();
        mirroredHingedMesh.hingeAngle = physicalRight
                ? transition.getIncomingHingeAngle()
                : transition.getTurningHingeAngle();

        if (physicalRight) {
            rendered = drawFlatLeaf(spreadCurrentLeftResource, leftFallback) && rendered;
            rendered = drawFlatLeaf(destinationRight, rightFallback) && rendered;
            if (transition.isTurningCurrentLeafVisible()) {
                rendered = drawLeaf(
                        spreadCurrentRightResource,
                        rightFallback,
                        hingedMesh,
                        turningState,
                        true) && rendered;
            }
            if (transition.isIncomingReverseLeafVisible()) {
                rendered = drawLeaf(
                        destinationLeft,
                        leftFallback,
                        mirroredHingedMesh,
                        incomingState,
                        true) && rendered;
            }
        } else {
            rendered = drawFlatLeaf(destinationLeft, leftFallback) && rendered;
            rendered = drawFlatLeaf(spreadCurrentRightResource, rightFallback) && rendered;
            if (transition.isTurningCurrentLeafVisible()) {
                rendered = drawLeaf(
                        spreadCurrentLeftResource,
                        leftFallback,
                        mirroredHingedMesh,
                        turningState,
                        true) && rendered;
            }
            if (transition.isIncomingReverseLeafVisible()) {
                rendered = drawLeaf(
                        destinationRight,
                        rightFallback,
                        hingedMesh,
                        incomingState,
                        true) && rendered;
            }
        }
        return rendered;
    }

    private boolean drawFlatLeaf(
            PageImage<Bitmap> resource,
            PageDisplayRect fallbackDisplayRect) {
        return drawLeaf(resource, fallbackDisplayRect, rightMesh, flatState, false);
    }

    private boolean drawLeaf(
            PageImage<Bitmap> resource,
            PageDisplayRect fallbackDisplayRect,
            GpuMesh mesh,
            PageState state,
            boolean active) {
        PageDisplayRect displayRect = displayRect(resource, fallbackDisplayRect);
        configureDisplayViewport(
                displayRect,
                PageOrientation.PORTRAIT,
                PlayLikeCurlModel.RIGHT_DEPTH);
        int displayWidth = displayRect.getWidthPx();
        int displayHeight = displayRect.getHeightPx();
        if (active) {
            return drawMovingPage(
                    mesh,
                    resource,
                    state,
                    PageOrientation.PORTRAIT,
                    displayWidth,
                    displayHeight);
        }
        return drawPage(
                mesh,
                resource,
                state,
                false,
                0f,
                PageOrientation.PORTRAIT,
                displayWidth,
                displayHeight);
    }

    private PageDisplayRect fullViewportRect() {
        return new PageDisplayRect(0, 0, viewportWidth, viewportHeight);
    }

    private PageDisplayRect leftHalfViewportRect() {
        int split = viewportWidth / 2;
        if (split <= 0) {
            return fullViewportRect();
        }
        return new PageDisplayRect(0, 0, split, viewportHeight);
    }

    private PageDisplayRect rightHalfViewportRect() {
        int split = viewportWidth / 2;
        if (split <= 0 || split >= viewportWidth) {
            return fullViewportRect();
        }
        return new PageDisplayRect(split, 0, viewportWidth, viewportHeight);
    }

    private PageDisplayRect displayRect(
            PageImage<Bitmap> resource,
            PageDisplayRect fallbackDisplayRect) {
        return resource != null && resource.hasExplicitDisplayRect()
                ? resource.getDisplayRect()
                : fallbackDisplayRect;
    }

    private void drawFixedPageMaterial(PageImage<Bitmap> resource) {
        if (resource == null || resource.getMaterial() == null) {
            throw new IllegalArgumentException("Page material is unavailable");
        }
        PageMaterial material = resource.getMaterial();
        PageDisplayRect clippingRect = material.getClippingRect();
        if (!clippingRect.fitsWithin(viewportWidth, viewportHeight)) {
            throw new IllegalArgumentException(
                    "Page material clipping rectangle exceeds the renderer surface");
        }
        clearMaterialRect(
                material.getDisplayRect(),
                clippingRect,
                material.getFrontPaperColorArgb());
        if (material.hasFixedBorderRect()) {
            clearMaterialRect(
                    material.getFixedBorderRect(),
                    clippingRect,
                    material.getReversePaperColorArgb());
        }
        drawFixedBorder(
                material.getDisplayRect(),
                clippingRect,
                material.getFixedBorderWidthPx(),
                material.getFixedBorderColorArgb());
        clearUncoveredBackground(activeDeck.getMaterial());
    }

    private void drawFixedBorder(
            PageDisplayRect rect,
            PageDisplayRect clippingRect,
            int widthPx,
            int colorArgb) {
        if (widthPx <= 0) {
            return;
        }
        int horizontalWidth = Math.min(widthPx, rect.getWidthPx());
        int verticalWidth = Math.min(widthPx, rect.getHeightPx());
        clearMaterialRect(
                new PageDisplayRect(
                        rect.getLeftPx(),
                        rect.getTopPx(),
                        rect.getRightPx(),
                        rect.getTopPx() + verticalWidth),
                clippingRect,
                colorArgb);
        clearMaterialRect(
                new PageDisplayRect(
                        rect.getLeftPx(),
                        rect.getBottomPx() - verticalWidth,
                        rect.getRightPx(),
                        rect.getBottomPx()),
                clippingRect,
                colorArgb);
        clearMaterialRect(
                new PageDisplayRect(
                        rect.getLeftPx(),
                        rect.getTopPx(),
                        rect.getLeftPx() + horizontalWidth,
                        rect.getBottomPx()),
                clippingRect,
                colorArgb);
        clearMaterialRect(
                new PageDisplayRect(
                        rect.getRightPx() - horizontalWidth,
                        rect.getTopPx(),
                        rect.getRightPx(),
                        rect.getBottomPx()),
                clippingRect,
                colorArgb);
    }

    private void clearMaterialRect(
            PageDisplayRect rect,
            PageDisplayRect clippingRect,
            int colorArgb) {
        PageDisplayRect clipped = intersect(rect, clippingRect);
        if (clipped == null) {
            return;
        }
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        try {
            GLES20.glScissor(
                    clipped.getLeftPx(),
                    clipped.glBottomPx(viewportHeight),
                    clipped.getWidthPx(),
                    clipped.getHeightPx());
            GLES20.glClearColor(
                    colorChannel(colorArgb, 16),
                    colorChannel(colorArgb, 8),
                    colorChannel(colorArgb, 0),
                    colorChannel(colorArgb, 24));
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        } finally {
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        }
    }

    private static PageDisplayRect inset(PageDisplayRect rect, int insetPx) {
        if (insetPx <= 0
                || rect.getWidthPx() <= insetPx * 2
                || rect.getHeightPx() <= insetPx * 2) {
            return rect;
        }
        return new PageDisplayRect(
                rect.getLeftPx() + insetPx,
                rect.getTopPx() + insetPx,
                rect.getRightPx() - insetPx,
                rect.getBottomPx() - insetPx);
    }

    private static PageDisplayRect intersect(
            PageDisplayRect first,
            PageDisplayRect second) {
        int left = Math.max(first.getLeftPx(), second.getLeftPx());
        int top = Math.max(first.getTopPx(), second.getTopPx());
        int right = Math.min(first.getRightPx(), second.getRightPx());
        int bottom = Math.min(first.getBottomPx(), second.getBottomPx());
        return right <= left || bottom <= top
                ? null
                : new PageDisplayRect(left, top, right, bottom);
    }

    private void configureDisplayViewport(
            PageDisplayRect displayRect,
            PageOrientation orientation,
            float restingPlaneDepth) {
        if (!displayRect.fitsWithin(viewportWidth, viewportHeight)) {
            throw new IllegalArgumentException(
                    "Page display rectangle exceeds the renderer surface");
        }
        GLES20.glViewport(
                displayRect.getLeftPx(),
                displayRect.glBottomPx(viewportHeight),
                displayRect.getWidthPx(),
                displayRect.getHeightPx());
        configuredViewportRect = displayRect;
        updateMvp(
                displayRect.getWidthPx(),
                displayRect.getHeightPx(),
                orientation,
                restingPlaneDepth);
    }

    private boolean drawMovingPage(
            GpuMesh mesh,
            PageImage<Bitmap> resource,
            PageState state,
            PageOrientation orientation,
            int displayWidth,
            int displayHeight) {
        PageDisplayRect shadowClip = resource == null || resource.getMaterial() == null
                ? null
                : intersect(
                        resource.getMaterial().getDisplayRect(),
                        resource.getMaterial().getClippingRect());
        if (shadowClip != null) {
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
            try {
                GLES20.glScissor(
                        shadowClip.getLeftPx(),
                        shadowClip.glBottomPx(viewportHeight),
                        shadowClip.getWidthPx(),
                        shadowClip.getHeightPx());
                drawFoldShadow(
                        mesh,
                        resource,
                        state,
                        orientation,
                        displayWidth,
                        displayHeight);
            } finally {
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            }
        }
        return drawPage(
                mesh,
                resource,
                state,
                true,
                mesh.hinged ? 0f : PageReverseMaterialMix.fromCurlPosition(state.getCurlPosition()),
                orientation,
                displayWidth,
                displayHeight);
    }

    private void drawFoldShadow(
            GpuMesh mesh,
            PageImage<Bitmap> resource,
            PageState state,
            PageOrientation orientation,
            int displayWidth,
            int displayHeight) {
        if (resource == null) {
            return;
        }
        GpuTexture texture = texture(resource);
        if (!resource.isFiller() && texture == null) {
            return;
        }
        FoldShadowModel.State shadow = mesh.hinged
                ? FoldShadowModel.resolveHinged(mesh.hingeAngle, mesh.horizontallyMirrored)
                : FoldShadowModel.resolve(
                        mesh.role, state.getCurlPosition(), mesh.horizontallyMirrored);
        if (shadow.getOpacity() <= 0.001f) {
            return;
        }

        float pageRatio = PlayLikeCurlGeometry.pageRatio(
                displayWidth, displayHeight, orientation);
        float heightCorrection = (pageRatio - 1f) / 2f;
        float bottom = -heightCorrection;
        float top = pageRatio - heightCorrection;
        shadowPositionBuffer.clear();
        shadowPositionBuffer.put(new float[] {
                shadow.getStartX(), bottom, FoldShadowModel.SHADOW_DEPTH,
                shadow.getEndX(), bottom, FoldShadowModel.SHADOW_DEPTH,
                shadow.getStartX(), top, FoldShadowModel.SHADOW_DEPTH,
                shadow.getEndX(), top, FoldShadowModel.SHADOW_DEPTH
        }).position(0);
        shadowGradientBuffer.clear();
        shadowGradientBuffer.put(shadow.isDarkAtStart()
                ? new float[] {0f, 1f, 0f, 1f}
                : new float[] {1f, 0f, 1f, 0f}).position(0);
        shadowIndexBuffer.clear();
        shadowIndexBuffer.put(SHADOW_INDICES).position(0);

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
        GLES20.glUseProgram(shadowProgram);
        GLES20.glUniformMatrix4fv(shadowMatrixUniform, 1, false, mvpMatrix, 0);
        GLES20.glUniform1f(shadowOpacityUniform, shadow.getOpacity());
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFuncSeparate(
                GLES20.GL_SRC_ALPHA,
                GLES20.GL_ONE_MINUS_SRC_ALPHA,
                GLES20.GL_ONE,
                GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glDepthMask(false);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glEnableVertexAttribArray(shadowPositionAttribute);
        GLES20.glVertexAttribPointer(
                shadowPositionAttribute, 3, GLES20.GL_FLOAT, false, 0, shadowPositionBuffer);
        GLES20.glEnableVertexAttribArray(shadowGradientAttribute);
        GLES20.glVertexAttribPointer(
                shadowGradientAttribute, 1, GLES20.GL_FLOAT, false, 0, shadowGradientBuffer);
        GLES20.glDrawElements(
                GLES20.GL_TRIANGLES,
                SHADOW_INDICES.length,
                GLES20.GL_UNSIGNED_SHORT,
                shadowIndexBuffer);
        GLES20.glDisableVertexAttribArray(shadowPositionAttribute);
        GLES20.glDisableVertexAttribArray(shadowGradientAttribute);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glDepthMask(true);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glUseProgram(program);
        GLES20.glUniform1i(textureUniform, 0);
        GLES20.glUniform1i(overlayTextureUniform, 1);
        if (plateTextureUniform >= 0) {
            GLES20.glUniform1i(plateTextureUniform, 2);
        }
        if (reverseTextureUniform >= 0) {
            GLES20.glUniform1i(reverseTextureUniform, 3);
        }
    }

    private void preloadSpreadWindow() {
        // Deck preparation uploads the complete six-leaf window before readiness is reported.
    }

    private boolean drawPage(
            GpuMesh mesh,
            PageImage<Bitmap> resource,
            PageState state,
            boolean active,
            float reverseMaterialMix,
            PageOrientation orientation,
            int displayWidth,
            int displayHeight) {
        if (resource == null) {
            return false;
        }
        GpuTexture baseTexture = texture(resource);
        GpuTexture overlayTexture = overlayTexture(resource);
        PlateTexture plateTexture = plateTexture(resource);
        if (!resource.isFiller() && baseTexture == null) {
            return false;
        }
        if (resource.hasOverlay() && overlayTexture == null) {
            return false;
        }
        mesh.ensureGeometry(displayWidth, displayHeight, orientation);
        if (mesh.hinged) {
            PlayLikeCurlGeometry.updateHinged(mesh.geometry, mesh.hingeAngle);
        } else {
            PlayLikeCurlGeometry.update(mesh.geometry, state.getCurlPosition(), active);
        }
        mesh.uploadPositions();

        PageMaterial material = resource.getMaterial();
        // A turning leaf lifts toward the viewer and its perspective reaches past its resting
        // rectangle (most near vertical): it is drawn over the whole clipping area (the case),
        // not cut at its own edges. Resting leaves stay inside their rectangle.
        PageDisplayRect restingViewport = configuredViewportRect;
        boolean widened = active && material != null && restingViewport != null;
        PageDisplayRect drawableRect = material == null
                ? null
                : widened
                        ? material.getClippingRect()
                        : inset(material.getDisplayRect(), material.getFixedBorderWidthPx());
        PageDisplayRect clip = material == null || drawableRect == null
                ? null
                : intersect(drawableRect, material.getClippingRect());
        if (clip == null) {
            return false;
        }
        float[] matrix = mvpMatrix;
        if (widened) {
            PageDisplayRect area = material.getClippingRect();
            remapViewportMvp(
                    widenedMvpMatrix,
                    mvpMatrix,
                    restingViewport.getLeftPx(),
                    restingViewport.glBottomPx(viewportHeight),
                    restingViewport.getWidthPx(),
                    restingViewport.getHeightPx(),
                    area.getLeftPx(),
                    area.glBottomPx(viewportHeight),
                    area.getWidthPx(),
                    area.getHeightPx());
            GLES20.glViewport(
                    area.getLeftPx(),
                    area.glBottomPx(viewportHeight),
                    area.getWidthPx(),
                    area.getHeightPx());
            matrix = widenedMvpMatrix;
        }
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        GLES20.glFrontFace(mesh.horizontallyMirrored ? GLES20.GL_CW : GLES20.GL_CCW);
        try {
            GLES20.glScissor(
                    clip.getLeftPx(),
                    clip.glBottomPx(viewportHeight),
                    clip.getWidthPx(),
                    clip.getHeightPx());
            GLES20.glUniformMatrix4fv(matrixUniform, 1, false, matrix, 0);
            // Hinged leaves shade with the same flex profile as their geometry; other pages don't.
            GLES20.glUniform1f(hingeAngleUniform, mesh.hinged ? mesh.hingeAngle : 0f);
            GLES20.glUniform1f(hingeFlexUniform,
                    mesh.hinged ? PlayLikeCurlGeometry.hingeFlex(mesh.hingeAngle) : 0f);
            GLES20.glUniform1f(hingeShadeUniform, mesh.hinged ? PlayLikeCurlGeometry.HINGE_SHADE : 0f);
            GLES20.glUniform1f(hingeMirroredUniform, mesh.horizontallyMirrored ? 1f : 0f);
            // Only the turning leaf is cut through; resting leaves keep their filled cuts.
            GLES20.glUniform1f(cutThroughUniform, active ? 1f : 0f);
            drawPageTextures(resource, baseTexture, overlayTexture, plateTexture, reverseMaterialMix);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, mesh.positionBufferId);
            GLES20.glEnableVertexAttribArray(positionAttribute);
            GLES20.glVertexAttribPointer(positionAttribute, 3, GLES20.GL_FLOAT, false, 0, 0);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, mesh.textureBufferId);
            GLES20.glEnableVertexAttribArray(textureCoordinateAttribute);
            GLES20.glVertexAttribPointer(
                    textureCoordinateAttribute, 2, GLES20.GL_FLOAT, false, 0, 0);
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, mesh.indexBufferId);
            GLES20.glDrawElements(
                    GLES20.GL_TRIANGLES,
                    mesh.geometry.getIndices().length,
                    GLES20.GL_UNSIGNED_SHORT,
                    0);
            GLES20.glDisableVertexAttribArray(positionAttribute);
            GLES20.glDisableVertexAttribArray(textureCoordinateAttribute);
            return true;
        } finally {
            GLES20.glFrontFace(GLES20.GL_CCW);
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            if (widened) {
                GLES20.glViewport(
                        restingViewport.getLeftPx(),
                        restingViewport.glBottomPx(viewportHeight),
                        restingViewport.getWidthPx(),
                        restingViewport.getHeightPx());
            }
        }
    }

    /**
     * Writes into {@code out} the projection {@code mvp} re-expressed for a larger viewport, so a
     * vertex lands on the same window pixel as it did in the original viewport. Viewports are
     * given as left, GL bottom, width and height in pixels; matrices are column-major.
     */
    static void remapViewportMvp(
            float[] out,
            float[] mvp,
            int fromLeft,
            int fromBottom,
            int fromWidth,
            int fromHeight,
            int toLeft,
            int toBottom,
            int toWidth,
            int toHeight) {
        float scaleX = fromWidth / (float) toWidth;
        float scaleY = fromHeight / (float) toHeight;
        float offsetX = (2f * (fromLeft - toLeft) + fromWidth - toWidth) / toWidth;
        float offsetY = (2f * (fromBottom - toBottom) + fromHeight - toHeight) / toHeight;
        for (int column = 0; column < 4; column++) {
            int base = column * 4;
            float w = mvp[base + 3];
            out[base] = scaleX * mvp[base] + offsetX * w;
            out[base + 1] = scaleY * mvp[base + 1] + offsetY * w;
            out[base + 2] = mvp[base + 2];
            out[base + 3] = w;
        }
    }

    private void drawPageTextures(
            PageImage<Bitmap> resource,
            GpuTexture baseTexture,
            GpuTexture overlayTexture,
            PlateTexture plateTexture,
            float reverseMaterialMix) {
        int reverseColor = resource.getMaterial().getReversePaperColorArgb();
        GLES20.glUniform4f(
                reversePaperColorUniform,
                colorChannel(reverseColor, 16),
                colorChannel(reverseColor, 8),
                colorChannel(reverseColor, 0),
                colorChannel(reverseColor, 24));
        GLES20.glUniform1f(reverseMaterialMixUniform, reverseMaterialMix);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(
                GLES20.GL_TEXTURE_2D,
                baseTexture == null ? 0 : baseTexture.textureId);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(
                GLES20.GL_TEXTURE_2D,
                overlayTexture == null ? 0 : overlayTexture.textureId);
        GLES20.glUniform1f(hasOverlayUniform, overlayTexture == null ? 0f : 1f);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
        GLES20.glBindTexture(
                GLES20.GL_TEXTURE_2D,
                plateTexture == null ? 0 : plateTexture.textureId);
        if (hasPlateUniform >= 0) {
            GLES20.glUniform1f(hasPlateUniform, plateTexture == null ? 0f : 1f);
        }
        // Only a leaf that turns away shows its back; others skip the reverse texture.
        PlateTexture reverseTexture = reverseMaterialMix > 0f ? reverseTexture(resource) : null;
        GLES20.glActiveTexture(GLES20.GL_TEXTURE3);
        GLES20.glBindTexture(
                GLES20.GL_TEXTURE_2D,
                reverseTexture == null ? 0 : reverseTexture.textureId);
        if (hasReverseUniform >= 0) {
            GLES20.glUniform1f(hasReverseUniform, reverseTexture == null ? 0f : 1f);
        }
        applyOverlayFlow(overlayTexture);
        if (resource.isFiller()) {
            int color = resource.getFillerColorArgb();
            GLES20.glUniform1f(isFillerUniform, 1f);
            GLES20.glUniform4f(fillerColorUniform,
                    colorChannel(color, 16),
                    colorChannel(color, 8),
                    colorChannel(color, 0),
                    colorChannel(color, 24));
        } else {
            GLES20.glUniform1f(isFillerUniform, 0f);
            GLES20.glUniform4f(fillerColorUniform, 0f, 0f, 0f, 0f);
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }

    /** GL thread: flow state for the dynamic overlay whose boundary generation matches. */
    void setPageOverlayFlow(
            boolean enabled,
            int colorArgb,
            boolean multiply,
            long boundaryGeneration,
            float head) {
        overlayFlowEnabled = enabled;
        overlayFlowColorArgb = colorArgb;
        overlayFlowMultiply = multiply;
        overlayFlowBoundaryGeneration = boundaryGeneration;
        overlayFlowHead = Math.max(0f, Math.min(1f, head));
    }

    private void applyOverlayFlow(GpuTexture overlayTexture) {
        if (overlayFlowUniform < 0) {
            return;
        }
        boolean flow = overlayFlowEnabled
                && overlayTexture instanceof DynamicPageOverlayTexture;
        GLES20.glUniform1f(overlayFlowUniform, flow ? 1f : 0f);
        if (overlayMultiplyUniform >= 0) {
            GLES20.glUniform1f(overlayMultiplyUniform, flow && overlayFlowMultiply ? 1f : 0f);
        }
        if (!flow) {
            return;
        }
        long overlayBoundary =
                ((DynamicPageOverlayTexture) overlayTexture).ownership.getBoundaryGeneration();
        // An older mask than the flow clock is complete; a newer one has not started yet.
        float head = overlayBoundary == overlayFlowBoundaryGeneration
                ? overlayFlowHead
                : overlayBoundary < overlayFlowBoundaryGeneration ? 1f : 0f;
        float alpha = colorChannel(overlayFlowColorArgb, 24);
        GLES20.glUniform4f(
                overlayFlowColorUniform,
                colorChannel(overlayFlowColorArgb, 16) * alpha,
                colorChannel(overlayFlowColorArgb, 8) * alpha,
                colorChannel(overlayFlowColorArgb, 0) * alpha,
                alpha);
        GLES20.glUniform1f(overlayFlowHeadUniform, head);
    }

    private static float colorChannel(int color, int shift) {
        return ((color >>> shift) & 0xFF) / 255f;
    }

    private GpuTexture texture(PageImage<Bitmap> page) {
        if (page == null || page.isFiller()) {
            return null;
        }
        GpuTexture texture = textureCache.get(page.identityKey());
        return texture != null && texture.uploaded ? texture : null;
    }

    /**
     * GL thread: stores the living plates recorded for pages, keyed by logical page id, so a page
     * carries its plate as it was left whenever a later deck shows it again (turning back). A newer
     * recording of a page replaces the older one; the least recently recorded pages beyond
     * {@link #MAX_PAGE_PLATES} are dropped. Recordings may be smaller than the page; they are
     * sampled through the same coordinates. The bitmaps are recycled here.
     */
    void putPagePlates(Map<String, Bitmap> plates) {
        try {
            if (disposed || !glReady || !glContextCurrent()) {
                return;
            }
            for (Map.Entry<String, Bitmap> entry : plates.entrySet()) {
                Bitmap bitmap = entry.getValue();
                if (entry.getKey() == null || bitmap == null || bitmap.isRecycled()) {
                    continue;
                }
                PlateTexture texture = new PlateTexture();
                try {
                    texture.upload(bitmap);
                } catch (RuntimeException failure) {
                    texture.deleteGl();
                    continue;
                }
                PlateTexture previous = pagePlates.remove(entry.getKey());
                if (previous != null) {
                    previous.deleteGl();
                }
                pagePlates.put(entry.getKey(), texture);
            }
            Iterator<PlateTexture> oldest = pagePlates.values().iterator();
            while (pagePlates.size() > MAX_PAGE_PLATES && oldest.hasNext()) {
                oldest.next().deleteGl();
                oldest.remove();
            }
        } finally {
            for (Bitmap bitmap : plates.values()) {
                if (bitmap != null && !bitmap.isRecycled()) {
                    bitmap.recycle();
                }
            }
        }
    }

    /** GL thread: forgets every recorded plate (living plates off, layout replaced, disposal). */
    void clearPagePlates() {
        for (PlateTexture texture : pagePlates.values()) {
            texture.deleteGl();
        }
        pagePlates.clear();
    }

    /**
     * GL thread (Task 8): stores each page's reverse paper, keyed by logical page id: the page's
     * own paper and marks without its text, sampled mirrored for the back of the turning leaf.
     * A newer one replaces the older; the least recently stored beyond {@link #MAX_PAGE_REVERSES}
     * are dropped. Pages without one keep the flat reverse colour. The bitmaps are recycled here.
     */
    void putPageReverses(Map<String, Bitmap> reverses) {
        try {
            if (disposed || !glReady || !glContextCurrent()) {
                return;
            }
            for (Map.Entry<String, Bitmap> entry : reverses.entrySet()) {
                Bitmap bitmap = entry.getValue();
                if (entry.getKey() == null || bitmap == null || bitmap.isRecycled()) {
                    continue;
                }
                PlateTexture texture = new PlateTexture();
                try {
                    texture.upload(bitmap);
                } catch (RuntimeException failure) {
                    texture.deleteGl();
                    continue;
                }
                PlateTexture previous = pageReverses.remove(entry.getKey());
                if (previous != null) {
                    previous.deleteGl();
                }
                pageReverses.put(entry.getKey(), texture);
            }
            Iterator<PlateTexture> oldest = pageReverses.values().iterator();
            while (pageReverses.size() > MAX_PAGE_REVERSES && oldest.hasNext()) {
                oldest.next().deleteGl();
                oldest.remove();
            }
        } finally {
            for (Bitmap bitmap : reverses.values()) {
                if (bitmap != null && !bitmap.isRecycled()) {
                    bitmap.recycle();
                }
            }
        }
    }

    /** GL thread: forgets every stored reverse paper (layout replaced, disposal). */
    void clearPageReverses() {
        for (PlateTexture texture : pageReverses.values()) {
            texture.deleteGl();
        }
        pageReverses.clear();
    }

    private PlateTexture reverseTexture(PageImage<Bitmap> page) {
        if (page == null || page.isFiller() || pageReverses.isEmpty()) {
            return null;
        }
        PlateTexture texture = pageReverses.get(page.getLogicalPageId());
        return texture != null && texture.textureId != 0 ? texture : null;
    }

    private PlateTexture plateTexture(PageImage<Bitmap> page) {
        if (page == null || page.isFiller() || pagePlates.isEmpty()) {
            return null;
        }
        PlateTexture texture = pagePlates.get(page.getLogicalPageId());
        return texture != null && texture.textureId != 0 ? texture : null;
    }

    private GpuTexture overlayTexture(PageImage<Bitmap> page) {
        if (page == null || page.isFiller()) {
            return null;
        }
        DynamicPageOverlayTexture dynamic = dynamicPageOverlays.get(page.identityKey());
        if (dynamic != null) {
            PageOverlayImage<Bitmap> ownership = dynamic.ownership;
            PageMaterial material = page.getMaterial();
            boolean owned = activeDeck != null
                    && ownership.getDeckGenerationId() == activeDeck.getGenerationId()
                    && ownership.getOrdinal() == page.getOrdinal()
                    && material != null
                    && ownership.getLeafRole() == material.getLeafRole()
                    && ownership.getDestinationCommitIdentity() != null
                    && ownership.getReceiptIdentity() != null
                    && ownership.getVisualPageOrdinal() >= 0
                    && ownership.getAnchorGeneration() > 0
                    && ownership.getBoundaryGeneration() >= 0;
            return owned && dynamic.uploaded ? dynamic : null;
        }
        if (!page.hasOverlay()) {
            return null;
        }
        GpuTexture texture = textureCache.get(page.overlayIdentityKey());
        return texture != null && texture.uploaded ? texture : null;
    }

    private void updateMvp(
            int width,
            int height,
            PageOrientation orientation,
            float restingPlaneDepth) {
        Matrix.perspectiveM(
                projectionMatrix,
                0,
                PlayLikeCurlGeometry.FIELD_OF_VIEW_DEGREES,
                PlayLikeCurlGeometry.projectionAspect(width, height),
                0.1f,
                100f);
        Matrix.setIdentityM(modelMatrix, 0);
        Matrix.translateM(modelMatrix, 0, 0f, 0f, -PlayLikeCurlGeometry.CAMERA_DISTANCE);
        float scale = PlayLikeCurlGeometry.restingPlaneScale(
                width, height, orientation, restingPlaneDepth);
        Matrix.scaleM(modelMatrix, 0, scale, scale, 1f);
        Matrix.translateM(modelMatrix, 0, -0.5f, -0.5f, 0f);
        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, modelMatrix, 0);
    }

    private long activeGeneration() {
        return activeDeck == null ? -1L : activeDeck.getGenerationId();
    }

    private void reportFailure(
            long generationId,
            boolean recoverable,
            RenderFailureReason reason,
            String message,
            Throwable cause) {
        events.onRenderFailure(
                new RenderFailure(generationId, recoverable, reason, message, cause));
    }

    /**
     * A living plate recorded for one page, uploaded once and never re-read. It holds no page, so
     * a stored recording never keeps an old deck's raster alive.
     */
    private final class PlateTexture {
        int textureId;

        void upload(Bitmap bitmap) {
            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            textureId = ids[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
            int error = GLES20.glGetError();
            if (error != GLES20.GL_NO_ERROR) {
                deleteGl();
                throw new IllegalStateException(
                        "Plate texture upload failed with GLES error " + error);
            }
        }

        void deleteGl() {
            if (textureId != 0) {
                if (glContextCurrent()) {
                    int[] ids = {textureId};
                    GLES20.glDeleteTextures(1, ids, 0);
                } else {
                    noteContextlessGlOperation("delete");
                    orphanedTextureIds.add(textureId);
                }
            }
            textureId = 0;
        }
    }

    private final class DynamicPageOverlayTexture extends GpuTexture {
        private final PageOverlayImage<Bitmap> ownership;
        private final Bitmap bitmap;

        DynamicPageOverlayTexture(
                PageImage<Bitmap> page,
                PageOverlayImage<Bitmap> ownership) {
            super(page, false);
            this.ownership = Objects.requireNonNull(ownership, "ownership");
            this.bitmap = ownership.getContent();
            validateOverlayBitmap(page, bitmap);
        }

        @Override
        void ensureUploaded() {
            if (uploaded) {
                return;
            }
            validateOverlayBitmap(page, bitmap);
            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            textureId = ids[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
            int error = GLES20.glGetError();
            if (error != GLES20.GL_NO_ERROR) {
                deleteGl();
                throw new IllegalStateException(
                        "Overlay texture upload failed with GLES error " + error);
            }
            uploaded = true;
        }

        void dispose() {
            if (glReady) {
                deleteGl();
            } else {
                resetGl();
            }
            if (!bitmap.isRecycled()) {
                bitmap.recycle();
            }
        }

        long gpuBytes() {
            return PageRenderer.gpuBytes(page.getWidthPx(), page.getHeightPx());
        }
    }

    private static void validateOverlayBitmap(PageImage<Bitmap> page, Bitmap bitmap) {
        if (bitmap.isRecycled()) {
            throw new IllegalArgumentException(
                    "Overlay bitmap is recycled for " + page.getLogicalPageId());
        }
        if (bitmap.getWidth() != page.getWidthPx()
                || bitmap.getHeight() != page.getHeightPx()) {
            throw new IllegalArgumentException(
                    "Overlay dimensions differ from the current page");
        }
        if (bitmap.getConfig() != Bitmap.Config.ARGB_8888
                || !bitmap.isPremultiplied()
                || !bitmap.hasAlpha()) {
            throw new IllegalArgumentException(
                    "Overlay bitmap must be premultiplied ARGB_8888 with alpha");
        }
    }

    private class GpuTexture {
        final PageImage<Bitmap> page;
        private final boolean overlay;
        int textureId;
        boolean uploaded;

        GpuTexture(PageImage<Bitmap> page, boolean overlay) {
            if (page.isFiller()) {
                throw new IllegalArgumentException("Filler pages do not allocate GPU textures");
            }
            this.page = page;
            this.overlay = overlay;
        }

        void resetGl() {
            textureId = 0;
            uploaded = false;
        }

        void ensureUploaded() {
            if (uploaded) {
                return;
            }
            Bitmap bitmap = overlay ? page.getOverlayContent() : page.getContent();
            if (bitmap == null) {
                throw new IllegalStateException(
                        "Overlay bitmap is missing for " + page.getLogicalPageId());
            }
            if (bitmap.isRecycled()) {
                throw new IllegalStateException(
                        (overlay ? "Overlay bitmap" : "Bitmap")
                                + " was recycled for "
                                + page.getLogicalPageId());
            }
            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            textureId = ids[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(
                    GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
            int error = GLES20.glGetError();
            if (error != GLES20.GL_NO_ERROR) {
                deleteGl();
                throw new IllegalStateException(
                        "Texture upload failed with GLES error " + error);
            }
            uploaded = true;
        }

        void deleteGl() {
            if (textureId != 0) {
                if (glContextCurrent()) {
                    int[] ids = {textureId};
                    GLES20.glDeleteTextures(1, ids, 0);
                } else {
                    noteContextlessGlOperation("delete");
                    orphanedTextureIds.add(textureId);
                }
            }
            textureId = 0;
            uploaded = false;
        }
    }

    private final class GpuMesh {
        private final PageRole role;
        private final boolean horizontallyMirrored;
        private final boolean hinged;
        private float hingeAngle;
        private final FloatBuffer positionBuffer;
        private final FloatBuffer textureBuffer;
        private final ShortBuffer indexBuffer;
        private final int[] bufferIds = new int[3];
        private PageGeometry geometry;
        private int geometryWidth = -1;
        private int geometryHeight = -1;
        private PageOrientation geometryOrientation;
        private int positionBufferId;
        private int textureBufferId;
        private int indexBufferId;

        GpuMesh(PageRole role) {
            this(role, false);
        }

        GpuMesh(PageRole role, boolean horizontallyMirrored) {
            this(role, horizontallyMirrored, false);
        }

        GpuMesh(PageRole role, boolean horizontallyMirrored, boolean hinged) {
            this.role = role;
            this.horizontallyMirrored = horizontallyMirrored;
            this.hinged = hinged;
            geometry = PlayLikeCurlGeometry.createPage(role, 1, 1, PageOrientation.PORTRAIT);
            if (horizontallyMirrored) {
                mirrorTextureCoordinates(geometry.getTextureCoordinates());
            }
            positionBuffer = directFloatBuffer(geometry.getPositions().length);
            textureBuffer = directFloatBuffer(geometry.getTextureCoordinates().length);
            indexBuffer = directShortBuffer(geometry.getIndices().length);
        }

        void initializeGl() {
            dispose();
            GLES20.glGenBuffers(bufferIds.length, bufferIds, 0);
            positionBufferId = bufferIds[0];
            textureBufferId = bufferIds[1];
            indexBufferId = bufferIds[2];

            textureBuffer.clear();
            textureBuffer.put(geometry.getTextureCoordinates()).position(0);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, textureBufferId);
            GLES20.glBufferData(
                    GLES20.GL_ARRAY_BUFFER,
                    geometry.getTextureCoordinates().length * Float.BYTES,
                    textureBuffer,
                    GLES20.GL_STATIC_DRAW);

            indexBuffer.clear();
            indexBuffer.put(geometry.getIndices()).position(0);
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, indexBufferId);
            GLES20.glBufferData(
                    GLES20.GL_ELEMENT_ARRAY_BUFFER,
                    geometry.getIndices().length * Short.BYTES,
                    indexBuffer,
                    GLES20.GL_STATIC_DRAW);

            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, positionBufferId);
            GLES20.glBufferData(
                    GLES20.GL_ARRAY_BUFFER,
                    geometry.getPositions().length * Float.BYTES,
                    null,
                    GLES20.GL_DYNAMIC_DRAW);
            geometryWidth = -1;
            geometryHeight = -1;
            geometryOrientation = null;
        }

        void ensureGeometry(int width, int height, PageOrientation orientation) {
            if (width == geometryWidth
                    && height == geometryHeight
                    && orientation == geometryOrientation) {
                return;
            }
            geometry = PlayLikeCurlGeometry.createPage(role, width, height, orientation);
            if (horizontallyMirrored) {
                mirrorTextureCoordinates(geometry.getTextureCoordinates());
            }
            geometryWidth = width;
            geometryHeight = height;
            geometryOrientation = orientation;
        }

        void uploadPositions() {
            float[] positions = geometry.getPositions();
            positionBuffer.clear();
            if (horizontallyMirrored) {
                for (int offset = 0; offset < positions.length; offset += 3) {
                    positionBuffer.put(1f - positions[offset]);
                    positionBuffer.put(positions[offset + 1]);
                    positionBuffer.put(positions[offset + 2]);
                }
            } else {
                positionBuffer.put(positions);
            }
            positionBuffer.position(0);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, positionBufferId);
            GLES20.glBufferSubData(
                    GLES20.GL_ARRAY_BUFFER,
                    0,
                    positions.length * Float.BYTES,
                    positionBuffer);
        }

        void dispose() {
            if (positionBufferId != 0 || textureBufferId != 0 || indexBufferId != 0) {
                int[] ids = {positionBufferId, textureBufferId, indexBufferId};
                GLES20.glDeleteBuffers(ids.length, ids, 0);
            }
            positionBufferId = 0;
            textureBufferId = 0;
            indexBufferId = 0;
        }
    }

    private static void mirrorTextureCoordinates(float[] coordinates) {
        for (int offset = 0; offset < coordinates.length; offset += 2) {
            coordinates[offset] = 1f - coordinates[offset];
        }
    }

    private static int createProgram(String vertexSource, String fragmentSource) {
        int vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource);
        int fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource);
        int createdProgram = GLES20.glCreateProgram();
        GLES20.glAttachShader(createdProgram, vertexShader);
        GLES20.glAttachShader(createdProgram, fragmentShader);
        GLES20.glLinkProgram(createdProgram);
        int[] linkStatus = new int[1];
        GLES20.glGetProgramiv(createdProgram, GLES20.GL_LINK_STATUS, linkStatus, 0);
        if (linkStatus[0] != GLES20.GL_TRUE) {
            String log = GLES20.glGetProgramInfoLog(createdProgram);
            GLES20.glDeleteProgram(createdProgram);
            throw new IllegalStateException(
                    "Could not link PlayLikeCurl GLES2 program: " + log);
        }
        GLES20.glDeleteShader(vertexShader);
        GLES20.glDeleteShader(fragmentShader);
        return createdProgram;
    }

    private static int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] compileStatus = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compileStatus, 0);
        if (compileStatus[0] != GLES20.GL_TRUE) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IllegalStateException(
                    "Could not compile PlayLikeCurl GLES2 shader: " + log);
        }
        return shader;
    }

    private static FloatBuffer directFloatBuffer(int size) {
        return ByteBuffer.allocateDirect(size * Float.BYTES)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
    }

    private static ShortBuffer directShortBuffer(int size) {
        return ByteBuffer.allocateDirect(size * Short.BYTES)
                .order(ByteOrder.nativeOrder())
                .asShortBuffer();
    }
}
