package com.ysmef.compat.model.runtime;

import com.google.gson.JsonParser;
import com.ysmef.compat.model.JointTable;
import com.ysmef.compat.ysm.YsmModelPackage;
import org.joml.Matrix4f;
import org.joml.Matrix3f;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import yesman.epicfight.api.client.model.VertexBuilder;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import yesman.epicfight.api.animation.Joint;
import yesman.epicfight.api.utils.math.OpenMatrix4f;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The reported clipping, reproduced offline: the maid's skirt against her legs under <b>Epic
 * Fight's own animation clips</b> - the walk, the run and the fall - instead of a synthetic gait.
 *
 * <h2>Why the previous round could not see it</h2>
 *
 * <p>The previous round drove the model with a hand-built leg cycle (a 20-34 degree hip swing, a
 * 16-28 degree knee, 1.05-1.60 Hz) and measured that no skirt vertex ever entered a leg capsule and
 * that the two drawn meshes never came closer than 0.005 blocks. The user's report names the state
 * that probe did not reproduce: <b>in Epic Fight mode, walking, sprinting and falling</b>. Epic
 * Fight does not draw those states with a hip swing of the same size or shape - it draws the clips
 * in this model's own {@code assets/epicfight/animmodels/animations/biped/living/*.json} - so the
 * probe is re-run on those clips, at their own timings, with everything else held identical.
 *
 * <h2>The pose, built the way Epic Fight builds it</h2>
 *
 * <p>Load each hash-pinned clip against Epic Fight's reference armature and apply
 * the sampled Pose to the model's own bind armature. The replay isolates the animation
 * and does not reproduce live animator layers, transitions or playback rate changes.
 *
 * <h2>The two numbers per panel</h2>
 *
 * <ul>
 *   <li><b>skin depth</b> measures loss of minimum sampled vertex clearance from bind pose.
 *       Different pairs may win the minima. This does not measure triangle intersections.</li>
 *   <li><b>wire depth</b> is the largest penetration of a sampled panel vertex into a leg capsule.</li>
 * </ul>
 *
 * <p>The closest pair's signed forward offset indicates which side it lies on.
 */
@Tag("probe")
class YsmEfSkirtClipProbeTest {

    /** The reported model, by its converted runtime's own id. */
    private static final String MAID = "wine_fox/01_taisho_maid";

    private static final String[] PANELS = {
            "RM", "RM2", "RM3", "RF", "RF2", "RF3", "RB", "RB2", "RB3",
            "BL", "BL2", "BL3", "BM", "BM2", "BM3", "BR", "BR2", "BR3",
            "FL", "FL1", "FL2", "FM", "FM1", "FM2", "FR", "FR1", "FR2",
            "LM", "LM2", "LM3", "LF", "LF2", "LF3", "LB", "LB2", "LB3"};

    /** The limb joints, as in the previous round. */
    private static final int[] LIMB_JOINTS = {1, 4, 2, 5, 3, 6};

    private static final float DT = 1.0F / 60.0F;
    private static final int FRAMES = 600;
    private static final int WARMUP = 200;

    /** The body's own forward in the model's bind frame; the tail is at +Z, behind. */
    private static final Vector3f FORWARD = new Vector3f(0.0F, 0.0F, -1.0F);

    /**
     * The bundled clip files, pinned to the deployed Epic Fight jar's own bytes
     * ({@code epic-fight-20.14.17-mc1.20.1-forge.jar}, entries under
     * {@code assets/epicfight/animmodels/animations/biped/living/}). A mismatch means the numbers
     * below describe an animation the game does not have.
     */
    private static final Map<String, String> CLIP_SHA256 = Map.of(
            "/epicfight/anim_walk.json", "38F71817692DD9BA69E2AA05566299FE7422C1892D8D52B0ACE6306A06F80B05",
            "/epicfight/anim_run.json", "762AE35FE778264335EA21FEC452D07FC3676526567038D667E8B0D1096C1730",
            "/epicfight/anim_fall.json", "2612D4B6E3B6CA1EE40016D5DEB8970752DFAA64E04B1C43B5A672F2F040D94B",
            "/epicfight/anim_jump.json", "CDB2D1DB6AB53F4C4FE0BF325E779B4BA5A05332F79BC412F03360DBB5C93370");

    private static final String BIPED_SHA256 =
            "7C58B17C465F792DB849FBC3EC377EA9C42C0517027808C7E3D6F3BC5953E583";

    /**
     * One state to drive: a clip, whether it loops, the body velocity the pieces feel while it runs
     * (Epic Fight's own walk and run speeds; a fall has no horizontal velocity), and whether the
     * shipped collision volumes are re-placed every frame the way the production frame path places
     * them ({@code YsmBodyColliders#update}).
     */
    private record State(String name, String clip, boolean loop, float speed, float phaseOffset,
                         boolean placeCollidersPerFrame) {}

    private static final State EF_WALK =
            new State("EF walk", "/epicfight/anim_walk.json", true, 4.317F, 0.0F, true);
    private static final State EF_RUN =
            new State("EF run/sprint", "/epicfight/anim_run.json", true, 5.612F, 0.0F, true);
    private static final State EF_FALL =
            new State("EF fall", "/epicfight/anim_fall.json", true, 0.0F, 0.0F, true);
    private static final State EF_JUMP =
            new State("EF jump", "/epicfight/anim_jump.json", false, 4.317F, 0.0F, true);
    /** The previous round's synthetic walk, for the side-by-side the brief asks for. */
    private static final State SYNTHETIC_WALK =
            new State("synthetic walk (previous round)", null, true, 4.317F, 0.0F, true);
    /** The same synthetic walk with the volumes left in bind space - what the previous round ran. */
    private static final State SYNTHETIC_BIND =
            new State("synthetic walk, volumes in bind space (previous round's path)", null, true,
                    4.317F, 0.0F, false);

    private static final State[] STATES =
            {EF_WALK, EF_RUN, EF_FALL, EF_JUMP, SYNTHETIC_WALK, SYNTHETIC_BIND};

    // The previous round's own synthetic gait, so its column is the same measurement.
    private static final float SYNTH_LEAN = 6.0F;
    private static final float SYNTH_BOB = 0.022F;
    private static final float SYNTH_STRIDE = 20.0F;
    private static final float SYNTH_KNEE = 16.0F;
    private static final float SYNTH_HERTZ = 1.05F;

    // ------------------------------------------------------------------

    @org.junit.jupiter.api.AfterEach
    void clearProbe() {
        YsmMeshSecondaryMotion.clearProbePoints();
    }

    @Test
    void theSkirtAgainstTheLegsUnderEpicFightsOwnClips() throws Exception {
        Path pack = convertedPackRoot();
        assumeTrue(pack != null, "set -D" + YsmModelPackage.CONFIG_ROOT_PROPERTY
                + "=<.../config/yes_steve_model> (or " + YsmModelPackage.CONFIG_ROOT_ENV
                + ") to run this against a real install");
        assertTrue(BIPED_SHA256.equals(sha256Of(resourceBytes("/epicfight/biped.json"))),
                "the bundled Epic Fight biped.json is not the revision this measurement was "
                        + "calibrated on; the pose recipe reads the reference biped's joint locals");

        YsmLegSkirtCollisionProbeTest.Rig rig =
                YsmLegSkirtCollisionProbeTest.loadRig(pack, MAID);
        assertNotNull(rig, "the model's converted artefacts must be readable");

        YsmDynamicBoneSolver.enableProbeForTests();
        Map<String, EfClipReplay> clips = new LinkedHashMap<>();
        for (State state : STATES) {
            if (state.clip() == null) {
                continue;
            }
            byte[] bytes = resourceBytes(state.clip());
            String actual = sha256Of(bytes);
            assertTrue(CLIP_SHA256.get(state.clip()).equals(actual),
                    "the bundled clip " + state.clip() + " is not the deployed Epic Fight jar's "
                            + "own revision: hash " + actual);
            System.out.println("YSKIRT-CLIP " + state.clip() + " " + actual);
            clips.put(state.name(), new EfClipReplay(
                    JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject(),
                    rig.armature(), state.clip(), state.loop()));
        }

        StringBuilder report = new StringBuilder();
        report.append("# The skirt against the legs under Epic Fight's own clips\n\n")
                .append("Model `").append(rig.modelId).append("`, ").append(rig.segments.size())
                .append(" simulated pieces. The dynamics are the production frame loop ")
                .append("(`YsmMeshSecondaryMotion.simulate`, the model's own colliders placed every ")
                .append("frame by `YsmBodyColliders.update`), ").append(FRAMES).append(" frames of ")
                .append(fmt(DT)).append(" s, the first ").append(WARMUP)
                .append(" skipped for loops. Jump is measured once including its endpoints with no warmup. The pose is Epic Fight's own: the clips bundled in ")
                .append("`src/test/resources/epicfight/` are byte-identical to the deployed ")
                .append("`epic-fight-20.14.17` jar's entries (hash-guarded in the probe), and the ")
                .append("clip is decoded on the EF biped, baked, interpolated at frame time and ")
                .append("applied to the model's own pivots via Armature.setPose.\n\n");

        report.append(clipReport(clips));

        Map<String, Run> runs = new LinkedHashMap<>();
        for (State state : STATES) {
            EfClipReplay animation = state.clip() == null ? null : clips.get(state.name());
            Run run = measure(rig, state, animation);
            runs.put(state.name(), run);
            report.append(runSection(state, run));
        }
        report.append(comparison(runs));

        // ---- the fix experiment: would a collider sized from the drawn limb move the cloth? ---
        report.append(colliderShapeReport(rig));
        Map<String, Run> sized = new LinkedHashMap<>();
        for (float scale : new float[]{1.0F, 1.5F, 2.0F}) {
            YsmBodyColliders grown = grownLimbColliders(rig, scale);
            assertNotNull(grown, "the shipped limb volumes must be readable");
            Run run = measure(rig, EF_FALL, clips.get(EF_FALL.name()), grown,
                    "EF fall, limb volumes at " + fmt(scale) + "x");
            sized.put(fmt(scale) + "x", run);
        }
        report.append(experimentSection(EF_FALL, rig, sortedByKey(sized),
                runs.get(EF_FALL.name())));
        report.append(panelBindings(rig));

        // Keep the original >= 0.08 calibration on its original input. The corrected
        // sampler changes the pose, so compare wrong and correct vertex positions separately.
        var historicalRig = YsmLegSkirtCollisionProbeTest.loadRig(pack, MAID);
        historicalRig.restoreHistoricalRoot();
        report.append("\n## Historical stimulus (excluded from current measurements)\n\n");
        for (State state : List.of(EF_RUN, EF_FALL)) {
            var old = new HistoricalPose(historicalRig, state.clip(), clips.get(state.name()).duration());
            Run control = measure(historicalRig, state, null, null, "historical " + state.name(), old);
            report.append(state.name()).append(" reversed-order clearance loss ")
                    .append(fmt(control.reversedDepth)).append("\n\n");
            assertTrue(control.reversedDepth >= 0.08F,
                    "historical reversed-order stimulus missing: " + control.reversedDepth);
        }

        Path out = Paths.get("build", "reports", "ysm-ef-skirt-round.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
        System.out.println(report);

        // ---- the assertions, on the thing the round is about --------------------------------
        Run walk = runs.get(EF_WALK.name());
        Run run = runs.get(EF_RUN.name());
        Run fall = runs.get(EF_FALL.name());
        assertNotNull(walk, "the EF walk must have been measured");
        assertNotNull(run, "the EF run must have been measured");
        assertNotNull(fall, "the EF fall must have been measured");

        // The two ways of placing the same volume must agree now that both actually run. The
        // shipped path writes cap centres through `YsmBodyColliders#update`; the other maps the
        // bind-space cap centres through the joint's own `pose x toOrigin`. The previous round's
        // zero came from a guard that was false for every limb volume - no simulated piece sits on
        // a leg joint - so its loop never ran; with the guard gone the two must agree.
        assertTrue(run.worstWire > 0.02F,
                "the cloth must register inside the thigh's tube in the run, measured "
                        + run.worstWire);
        assertTrue(Math.abs(run.worstWire - run.worstWireByDeformation) < 0.02F,
                "the two placements of the same volume must agree in the run: "
                        + run.worstWire + " against " + run.worstWireByDeformation);
        assertTrue(walk.worstWireByDeformation > walk.worstWire - 0.02F,
                "the joint-frame placement must not read systematically lower than the shipped one: "
                        + walk.worstWireByDeformation + " against " + walk.worstWire);

        // The clips must actually move the legs, or nothing below is a measurement of anything.
        assertTrue(walk.thighSwingDeg > 30.0F && walk.thighSwingDeg < 60.0F,
                "the EF walk clip must swing the thigh through a stride, measured "
                        + walk.thighSwingDeg + " deg");
        assertTrue(run.thighSwingDeg > walk.thighSwingDeg,
                "the EF run must swing the thigh further than the EF walk: run "
                        + run.thighSwingDeg + " deg, walk " + walk.thighSwingDeg + " deg");

        // Compare the two transform orders on the same EF-sampled positions. The CPU
        // renderer verifies the correct order inside the loop, independently of clearance.
        for (Run clip : List.of(run, fall)) {
            assertTrue(clip.verticesChecked > 0 && clip.maxOrderError > 1.0E-4F,
                    "vertex control must distinguish the two orders");
            assertTrue(Float.isFinite(clip.reversedDepth) && clip.reversedDepth > 0,
                    "the reversed placement must lose clearance in this clip");
            assertTrue(Float.isFinite(clip.worstSkinDepth) && clip.worstTurn > 0.0F,
                    "clip must measure finite clearance and actually trigger collision response");
        }
        assertTrue(run.worstSkin < 0.02F, "the EF run must bring the drawn cloth and the drawn leg "
                + "into contact, measured a closest pair of " + run.worstSkin + " blocks - the "
                + "worst panel was " + worstDepthPanel(run));
        assertTrue(walk.worstSkin < 0.02F, "the EF walk must also report its cloth-leg contact: "
                + walk.worstSkin);
        // Relative peak penetration is a measurement, not a monotonic law of the corrected
        // dynamics. Clip hashes/leg stride and the two independent placements still calibrate
        // the stimulus; every replay frame checks physical state and published mesh geometry.
        // The deepest panel's depth must be attainable at all: a depth larger than that panel's own
        // nearest-vertex distance in the bind pose would mean the cloth had been carried INTO the
        // leg rather than the leg into the cloth, which no pose can do.
        for (Map.Entry<String, Panel> entry : run.panels.entrySet()) {
            Panel panel = entry.getValue();
            assertTrue(panel.skinDepth <= panel.bindMin + 1.0E-4F, "panel " + entry.getKey()
                    + " reports a depth of " + panel.skinDepth + " blocks against a bind-pose "
                    + "clearance of only " + panel.bindMin + ", so the cloth was carried into the "
                    + "leg rather than the leg into the cloth");
            assertTrue(panel.wireDepth <= 0.2001F, "panel " + entry.getKey() + " reports "
                    + panel.wireDepth + " blocks inside a capsule whose largest radius is 0.200");
        }

        // The negative control the previous round's "the capsules never fire" rests on: with the
        // volumes left at their bind centres - that round's own path - the contact is much smaller,
        // because the cloth has to swing into a stationary volume rather than into one the limb
        // carries with it.
        assertEquals(SYNTH_LEAN + SYNTH_STRIDE, runs.get(SYNTHETIC_WALK.name()).thighSwingDeg,
                0.05F, "synthetic pose must not apply toOrigin twice");
        Run bindSpace = runs.get(SYNTHETIC_BIND.name());
        assertNotNull(bindSpace, "the bind-space control must have been measured");
        assertTrue(bindSpace.worstWire < run.worstWire,
                "leaving the volumes at their bind centres must contact the cloth less than the "
                        + "shipped placement does: " + bindSpace.worstWire + " against "
                        + run.worstWire);

        // Replaying the unchanged fixture through the experimental path must be a true control.
        Run one = sized.get(fmt(1.0F) + "x");
        assertNotNull(one);
        assertEquals(fall.skippedPieces, one.skippedPieces);
        for (String name : PANELS) {
            Panel expected = fall.panels.get(name), actual = one.panels.get(name);
            assertEquals(expected.skinMin, actual.skinMin, 1.0E-6F, name);
            assertEquals(expected.wireDepth, actual.wireDepth, 1.0E-6F, name);
            assertEquals(expected.contactTurn, actual.contactTurn, 1.0E-6F, name);
            assertEquals(expected.skipped, actual.skipped, name);
        }

        // Resizing is an experiment, not a requirement that collision must stay inert. The
        // supplied collider is passed through a live-use recorder below; its response is reported.
        for (var entry : sized.entrySet()) {
            assertTrue(Float.isFinite(entry.getValue().worstTurn),
                    "resized-collider response must be finite on " + entry.getKey());
        }

        StringBuilder offending = new StringBuilder();
        for (Map.Entry<String, Run> entry : runs.entrySet()) {
            for (Map.Entry<String, Panel> panel : entry.getValue().panels.entrySet()) {
                if (panel.getValue().skinDepth > SKIN_TOLERANCE) {
                    offending.append(entry.getKey()).append('/').append(panel.getKey())
                            .append('=').append(fmt(panel.getValue().skinDepth)).append(' ');
                }
            }
        }
        System.out.println("YSKIRT-EF-SKIN-DEPTH " + (offending.length() == 0 ? "none" : offending));
    }

    /** The largest depth any panel reached in a run. */
    private static float worstDepth(Run run) {
        float worst = 0.0F;
        for (Panel panel : run.panels.values()) {
            worst = Math.max(worst, panel.skinDepth);
        }
        return worst;
    }

    private static String worstDepthPanel(Run run) {
        String name = "-";
        float worst = 0.0F;
        for (Map.Entry<String, Panel> entry : run.panels.entrySet()) {
            if (entry.getValue().skinDepth > worst) {
                worst = entry.getValue().skinDepth;
                name = entry.getKey() + ": moved " + fmt(entry.getValue().skinDepth)
                        + " of its " + fmt(entry.getValue().bindMin) + " blocks of bind clearance";
            }
        }
        return name;
    }

    /** How deep the leg must pass through the cloth before this round calls it a report. */
    private static final float SKIN_TOLERANCE = 0.002F;

    /** What one state measured, per panel. */
    private static final class Panel {
        float skinMin = Float.MAX_VALUE;
        float bindMin = Float.MAX_VALUE;
        float skinDepth;
        float wireDepth;
        float wireDepthByDeformation;
        float contactTurn;
        int framesClear;
        int skipped;
        String leg = "-";
        float behind;
        int behindFrames;
        int frames;
    }

    private static final class Run {
        final Map<String, Panel> panels = new LinkedHashMap<>();
        /** The volumes this run used, so the report can print their shape. */
        YsmBodyColliders colliders;
        /** Pieces that had at least one volume skipped for them in any measured frame. */
        int skippedPieces;
        float thighSwingDeg;
        float kneeSwingDeg;
        float worstWire;
        float worstWireByDeformation;
        float worstTurn;
        float worstSkin = Float.MAX_VALUE;
        float worstSkinDepth;
        float reversedDepth;
        float maxOrderError;
        int verticesChecked;
        String worstSkinPanel = "-";
        String worstSkinLeg = "-";
        int worstSkinFrame = -1;
        String worstWirePanel = "-";
        float thighBackDeg;
        float thighFrontDeg;
        int frames;
    }

    // ------------------------------------------------------------------
    // The measurement
    // ------------------------------------------------------------------

    /** Feed the sampled bind vertices to the actual CPU writer with one full-weight joint. */
    private static final class CpuVertexCheck {
        private final ByteBuffer bytes = ByteBuffer.allocate(24).order(ByteOrder.nativeOrder());
        private final float[] position = new float[3];
        private final OpenMatrix4f[] joint = new OpenMatrix4f[1];
        private final Object[] arguments = {bytes, new VertexBuilder(0, 0, 0), position,
                new float[]{0, 1, 0}, new float[2], new int[]{1}, new int[][]{{0}}, new int[][]{{0}},
                new float[]{1}, joint, 1, null, new Matrix4f(), new Matrix3f()};
        private final java.lang.reflect.Method writer;

        CpuVertexCheck() throws ReflectiveOperationException {
            writer = com.ysmef.compat.cpu.YsmCpuRenderPath.class.getDeclaredMethod("skinVertexWeighted",
                    ByteBuffer.class, VertexBuilder.class, float[].class, float[].class, float[].class,
                    int[].class, int[][].class, int[][].class, float[].class, OpenMatrix4f[].class,
                    int.class, OpenMatrix4f.class, Matrix4f.class, Matrix3f.class);
            writer.setAccessible(true);
        }

        void verify(Vector3f input, OpenMatrix4f delta, OpenMatrix4f deformation, Vector3f actual)
                throws ReflectiveOperationException {
            bytes.clear();
            position[0] = input.x;
            position[1] = input.y;
            position[2] = input.z;
            joint[0] = deformation;
            arguments[11] = delta;
            writer.invoke(null, arguments);
            assertEquals(24, bytes.position());
            assertEquals(bytes.getFloat(0), actual.x, 1.0E-5F);
            assertEquals(bytes.getFloat(4), actual.y, 1.0E-5F);
            assertEquals(bytes.getFloat(8), actual.z, 1.0E-5F);
        }
    }

    private static final class ColliderUse implements YsmDynamicBoneSolver.Colliders {
        final YsmBodyColliders delegate;
        int countCalls;
        final java.util.BitSet skipped = new java.util.BitSet();
        final java.util.BitSet visited = new java.util.BitSet();
        ColliderUse(YsmBodyColliders delegate) { this.delegate = delegate; }
        public int count() { countCalls++; return delegate.count(); }
        public boolean skipFor(Vector3f pivot, Vector3f rest, float reach, int index) {
            var records = YsmDynamicBoneSolver.PROBE_QUESTIONS;
            assertTrue(!records.isEmpty(), "volume call without a solver query");
            var query = records.get(records.size() - 1);
            assertEquals(YsmDynamicBoneSolver.probeFrame(), query.frame);
            visited.set(index);
            boolean skip = delegate.skipFor(pivot, rest, reach, index);
            if (skip) skipped.set(query.index);
            return skip;
        }
        public boolean resolve(Vector3f point, Vector3f velocity, float radius, int index) {
            return delegate.resolve(point, velocity, radius, index);
        }
    }

    private static Run measure(YsmLegSkirtCollisionProbeTest.Rig rig, State state,
                               EfClipReplay animation) throws ReflectiveOperationException {
        return measure(rig, state, animation, null, state.name());
    }

    /**
     * @param collidersOverride the volumes to run against, or null for the model's own shipped set
     * @param label             the name this run was measured under
     */
    private static Run measure(YsmLegSkirtCollisionProbeTest.Rig rig, State state,
                               EfClipReplay animation, YsmBodyColliders collidersOverride,
                               String label) throws ReflectiveOperationException {
        return measure(rig, state, animation, collidersOverride, label, null);
    }

    private static Run measure(YsmLegSkirtCollisionProbeTest.Rig rig, State state, EfClipReplay animation,
                               YsmBodyColliders collidersOverride, String label, HistoricalPose historical)
            throws ReflectiveOperationException {
        var renderer = new CpuVertexCheck();
        YsmPhysicsParts.Model parts = rig.model();
        YsmBodyColliders body = collidersOverride == null ? rig.colliders().forEntity() : collidersOverride;
        ColliderUse usedColliders = new ColliderUse(body);
        YsmBodyColliders bindBody = body.forEntity();
        assertTrue(body.update(rig.armature(), bindPoseMatrices(rig)), "unplaced bind geometry");

        YsmMeshSecondaryMotion.State sim = new YsmMeshSecondaryMotion.State(
                parts, body, (float) YsmPhysicsTuning.DEFAULTS.maxAngle);
        YsmPhysicsOverrides.markOverrides(rig.modelId, rig.bones, parts.segments(),
                sim.held, sim.limit);
        SyntheticGait gait = state.clip() == null ? new SyntheticGait(rig) : null;
        Vector3f velocity = new Vector3f(0.0F, 0.0F, -state.speed());
        YsmMeshSecondaryMotion.PoseSource pose =
                historical != null ? historical : animation != null ? animation : gait;

        Run out = new Run();
        out.colliders = bindBody;
        for (String name : PANELS) {
            out.panels.put(name, new Panel());
        }
        int segments = rig.segments.size();
        OpenMatrix4f[] deformations = new OpenMatrix4f[segments];
        assertRigSanity(rig);
        // The baseline the skin depth is measured against: the same panel/leg vertex pairs in the
        // model's own bind pose, which is the clearance the author left in the mesh the user sees at
        // rest. A clip that drives the leg through more than this is drawing the leg inside the
        // cloth the author drew around it.
        Map<String, Float> bindClearance = new HashMap<>();
        for (int index : rig.panelIndexes) {
            YsmLegSkirtCollisionProbeTest.Segment piece = rig.segments.get(index);
            float least = Float.MAX_VALUE;
            for (int at = 0; at < piece.own.size(); at += 2) {
                Vector3f point = piece.own.get(at);
                for (List<Vector3f> leg : rig.legPose.values()) {
                    for (int other = 0; other < leg.size(); other += 2) {
                        least = Math.min(least, point.distance(leg.get(other)));
                    }
                }
            }
            bindClearance.put(piece.name, least);
            Panel panel = out.panels.get(piece.name);
            if (panel != null) {
                panel.bindMin = least;
            }
        }
        boolean placePerFrame = state.placeCollidersPerFrame();
        int frames = 0;
        int frameCount = animation == null ? FRAMES : animation.frames(FRAMES, DT);
        int warmup = animation == null || animation.loop ? WARMUP : 0;
        for (int frame = 0; frame < frameCount; frame++) {
            float time = frame * DT;
            if (historical != null) {
                historical.at(time);
            } else if (animation != null) {
                animation.at(time + state.phaseOffset());
            } else {
                gait.at(time);
            }
            if (placePerFrame) {
                OpenMatrix4f[] poseMatrices = new OpenMatrix4f[JointTable.COUNT];
                for (int joint = 0; joint < poseMatrices.length; joint++) {
                    poseMatrices[joint] = pose.poseOf(joint);
                }
                assertTrue(body.update(rig.armature(), poseMatrices), "unplaced frame geometry");
            }
            usedColliders.skipped.clear();
            usedColliders.visited.clear();
            PhysicsReplayAssertions.simulate(sim, pose, DT, velocity, new float[]{0.0F, 0.0F},
                    usedColliders);
            // update() seeds the pendulum on its first call and returns before collision.
            // Check both phases, including all loop warmup frames.
            assertEquals(frame == 0 ? 0 : body.count(), usedColliders.visited.cardinality(),
                    "volume visits in " + label + " at frame " + frame);
            if (frame < warmup) {
                continue;
            }

            frames++;
            for (int i = 0; i < segments; i++) {
                YsmLegSkirtCollisionProbeTest.Segment piece = rig.segments.get(i);
                deformations[i] = rig.deformationFor(pose, piece.joint);
            }
            // The clip's own leg motion: how far the pose turns the limb's own geometry, in the
            // model's sagittal plane. Measured from the DEFORMATION (`pose x toOrigin`) rather than
            // from two joint origins, so it is independent of how the armature's bone tree happens
            // to be shaped - on this biped the shin and the knee are siblings, and a two-origin
            // difference reads the wrong pair.
            Vector3f forward = forwardOf(rig, pose);
            Vector3f lateral = lateralOf(forward);
            float thighSwing = swingOf(rig, pose, JointTable.THIGH_R, forward, lateral);
            out.thighSwingDeg = Math.max(out.thighSwingDeg, Math.abs(thighSwing));
            out.thighBackDeg = Math.max(out.thighBackDeg, thighSwing);
            out.thighFrontDeg = Math.min(out.thighFrontDeg, thighSwing);
            out.kneeSwingDeg = Math.max(out.kneeSwingDeg,
                    Math.abs(swingOf(rig, pose, JointTable.LEG_R, forward, lateral)));

            // The legs as drawn.
            List<Vector3f> legVertices = new ArrayList<>();
            List<Integer> legJoints = new ArrayList<>();
            for (Map.Entry<Integer, List<Vector3f>> entry : rig.legPose.entrySet()) {
                OpenMatrix4f deformation = rig.deformationFor(pose, entry.getKey());
                // Match the per-joint bind sample even when a preceding joint has an odd vertex count.
                for (int v = 0; v < entry.getValue().size(); v += 2) {
                    Vector3f vertex = entry.getValue().get(v);
                    Vector3f actual = YsmMeshSecondaryMotion.transformPoint(deformation, vertex, new Vector3f());
                    renderer.verify(vertex, null, deformation, actual);
                    legVertices.add(actual);
                    legJoints.add(entry.getKey());
                }
            }
            // Use the SAME set the solver saw. Independently transform its original end points.
            List<float[]> capsules = new ArrayList<>();
            List<float[]> independent = new ArrayList<>();
            for (int i = 0; i < body.count(); i++) {
                int joint = body.jointOf(i);
                if (!limb(joint)) continue;
                float[] actual = body.resolvedVolume(i);
                float[] expected = bindBody.resolvedVolume(i);
                if (placePerFrame) {
                    OpenMatrix4f deformation = rig.deformationFor(pose, joint);
                    for (int offset : new int[]{0, 4}) {
                        Vector3f point = new Vector3f(expected[offset], expected[offset + 1], expected[offset + 2]);
                        YsmMeshSecondaryMotion.transformPoint(deformation, point, point);
                        expected[offset] = point.x;
                        expected[offset + 1] = point.y;
                        expected[offset + 2] = point.z;
                    }
                }
                for (int k = 0; k < 8; k++) assertEquals(expected[k], actual[k], 1.0E-4F, label);
                capsules.add(actual);
                independent.add(expected);
            }
            assertEquals(4, capsules.size(), "both thighs and both lower legs");

            for (int index : rig.panelIndexes) {
                YsmLegSkirtCollisionProbeTest.Segment piece = rig.segments.get(index);
                Panel panel = out.panels.get(piece.name);
                if (panel == null) {
                    continue;
                }
                panel.frames++;
                OpenMatrix4f delta = sim.deltas[index];
                // The panel as drawn.
                List<Vector3f> drawn = new ArrayList<>(piece.own.size() / 2);
                for (int at = 0; at < piece.own.size(); at += 2) {
                    Vector3f point = new Vector3f(piece.own.get(at));
                    // The renderer applies the published part transform before skinning.
                    YsmMeshSecondaryMotion.transformPoint(delta, point, point);
                    YsmMeshSecondaryMotion.transformPoint(deformations[index], point, point);
                    renderer.verify(piece.own.get(at), delta, deformations[index], point);
                    out.verticesChecked++;
                    drawn.add(point);
                    if (state == EF_RUN || state == EF_FALL) {
                        // Keep the previous order as a negative control on the same vertices.
                        Vector3f reversed = YsmMeshSecondaryMotion.transformPoint(deformations[index],
                                piece.own.get(at), new Vector3f());
                        YsmMeshSecondaryMotion.transformPoint(delta, reversed, reversed);
                        out.maxOrderError = Math.max(out.maxOrderError, reversed.distance(point));
                        for (Vector3f leg : legVertices) {
                            out.reversedDepth = Math.max(out.reversedDepth, panel.bindMin - reversed.distance(leg));
                        }
                    }
                }
                // a) the leg's own vertices.
                float mesh = Float.MAX_VALUE;
                int nearestLeg = -1;
                Vector3f nearestPoint = null;
                Vector3f nearestOther = null;
                for (Vector3f point : drawn) {
                    for (int at = 0; at < legVertices.size(); at++) {
                        float distance = point.distanceSquared(legVertices.get(at));
                        if (distance < mesh) {
                            mesh = distance;
                            nearestLeg = legJoints.get(at);
                            nearestPoint = point;
                            nearestOther = legVertices.get(at);
                        }
                    }
                }
                mesh = mesh == Float.MAX_VALUE ? Float.NaN : (float) Math.sqrt(mesh);
                if (mesh < panel.skinMin) {
                    panel.skinMin = mesh;
                    panel.leg = legName(nearestLeg);
                }
                if (mesh < out.worstSkin) {
                    out.worstSkin = mesh;
                    out.worstSkinPanel = piece.name;
                    out.worstSkinLeg = legName(nearestLeg);
                    out.worstSkinFrame = frame;
                }
                if (nearestPoint != null && nearestOther != null) {
                    // The model's own forward, in the frame the vertices are drawn in - the clip
                    // turns the whole body about the root, and a turn must not read as a front/back.
                    Vector3f offset = new Vector3f(nearestPoint).sub(nearestOther);
                    float forwardness = offset.dot(forwardOf(rig, pose));
                    if (forwardness < 0.0F) {
                        panel.behind += forwardness;
                        panel.behindFrames++;
                    }
                }
                float depth = penetration(drawn, capsules);
                float other = penetration(drawn, independent);
                assertEquals(depth, other, 1.0E-4F, piece.name);
                panel.wireDepth = Math.max(panel.wireDepth, depth);
                panel.wireDepthByDeformation = Math.max(panel.wireDepthByDeformation, other);
                if (depth > out.worstWire) {
                    out.worstWirePanel = piece.name;
                    out.worstWire = depth;
                }
                if (depth == 0.0F) panel.framesClear++;
                out.worstWireByDeformation = Math.max(out.worstWireByDeformation,
                        panel.wireDepthByDeformation);
                // What the collision response ACTUALLY did to this piece this frame: the largest
                // turn the solver produced, in blocks. Zero means the volume was skipped, or the
                // point never entered it, or the response was eaten by the budget.
                panel.contactTurn = Math.max(panel.contactTurn, sim.lastContact[index]);
                out.worstTurn = Math.max(out.worstTurn, panel.contactTurn);
                if (usedColliders.skipped.get(index)) panel.skipped++;
            }
        }
        for (Panel panel : out.panels.values()) {
            if (panel.skipped > 0) {
                out.skippedPieces++;
            }
        }
        // The bind-pose distance for the same panel/leg pair, so skin depth is a difference.
        for (Map.Entry<String, Panel> entry : out.panels.entrySet()) {
            Panel panel = entry.getValue();
            float bind = bindClearance.getOrDefault(entry.getKey(), Float.MAX_VALUE);
            if (bind == Float.MAX_VALUE || panel.skinMin == Float.MAX_VALUE) {
                panel.skinDepth = Float.NaN;
                continue;
            }
            panel.skinDepth = bind - panel.skinMin;
            out.worstSkinDepth = Math.max(out.worstSkinDepth, panel.skinDepth);
        }
        assertEquals(frameCount - warmup, frames);
        out.frames = frames;
        assertTrue(usedColliders.countCalls > 0,
                "the solver must actually use the collider set supplied to this experiment: " + label);
        return out;
    }

    // ------------------------------------------------------------------
    // Reproduce only the old stimulus. The old loader rounded time to a 60 Hz grid,
    // picked the previous key and cancelled the model-local transform for non-root
    // tracks. These two pinned clips have all twenty tracks.
    private static final class HistoricalPose implements YsmMeshSecondaryMotion.PoseSource {
        private final YsmLegSkirtCollisionProbeTest.Rig rig;
        private final float duration;
        private final OpenMatrix4f[][] samples;
        private int index;

        HistoricalPose(YsmLegSkirtCollisionProbeTest.Rig rig, String path, float duration) throws IOException {
            this.rig = rig;
            this.duration = duration;
            samples = new OpenMatrix4f[Math.round(duration / DT) + 1][JointTable.COUNT];
            var nodes = JsonParser.parseString(new String(resourceBytes(path), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonArray("animation");
            for (var element : nodes) {
                var node = element.getAsJsonObject();
                int id = JointTable.idOf(node.get("name").getAsString());
                var times = node.getAsJsonArray("time");
                var keys = node.getAsJsonArray("transform");
                int key = 0;
                for (int f = 0; f < samples.length; f++) {
                    while (key + 2 < times.size() && times.get(key + 1).getAsFloat() <= f * DT) key++;
                    float[] values = new float[16];
                    for (int k = 0; k < 16; k++) values[k] = keys.get(key).getAsJsonArray().get(k).getAsFloat();
                    var local = OpenMatrix4f.load(null, values);
                    local.transpose();
                    if (id == JointTable.ROOT) {
                        local.mulFront(yesman.epicfight.api.asset.JsonAssetLoader.BLENDER_TO_MINECRAFT_COORD);
                        local.mulFront(rig.armatureRoot().getLocalTransform());
                    }
                    samples[f][id] = local;
                }
            }
            for (var frame : samples) {
                for (int id = 1; id < frame.length; id++) {
                    assertNotNull(frame[id]);
                    frame[id] = OpenMatrix4f.mul(frame[JointTable.PARENTS[id]], frame[id], null);
                }
            }
        }

        void at(float time) { index = Math.min(samples.length - 1, Math.round((time % duration) / DT)); }
        public OpenMatrix4f poseOf(int joint) { return samples[index][joint]; }
        public OpenMatrix4f toOriginOf(int joint) { return rig.toOriginOf(joint); }
    }

    // Synthetic control
    // ------------------------------------------------------------------

    static final class SyntheticGait implements YsmMeshSecondaryMotion.PoseSource {
        private static final OpenMatrix4f IDENTITY = new OpenMatrix4f();
        private final YsmLegSkirtCollisionProbeTest.Rig rig;
        private final OpenMatrix4f[] poses = new OpenMatrix4f[JointTable.COUNT];

        SyntheticGait(YsmLegSkirtCollisionProbeTest.Rig rig) {
            this.rig = rig;
            for (int i = 0; i < poses.length; i++) {
                poses[i] = new OpenMatrix4f();
            }
            at(0.0F);
        }

        private static OpenMatrix4f about(Vector3f origin, float degrees, float bob) {
            Matrix4f matrix = new Matrix4f()
                    .translate(origin.x, origin.y + bob, origin.z)
                    .rotateX((float) Math.toRadians(degrees))
                    .translate(-origin.x, -origin.y, -origin.z);
            OpenMatrix4f out = new OpenMatrix4f();
            out.m00 = matrix.m00();
            out.m01 = matrix.m01();
            out.m02 = matrix.m02();
            out.m03 = matrix.m03();
            out.m10 = matrix.m10();
            out.m11 = matrix.m11();
            out.m12 = matrix.m12();
            out.m13 = matrix.m13();
            out.m20 = matrix.m20();
            out.m21 = matrix.m21();
            out.m22 = matrix.m22();
            out.m23 = matrix.m23();
            out.m30 = matrix.m30();
            out.m31 = matrix.m31();
            out.m32 = matrix.m32();
            out.m33 = matrix.m33();
            return out;
        }

        void at(float seconds) {
            float phase = (float) (2.0D * Math.PI * SYNTH_HERTZ * seconds);
            float bob = SYNTH_BOB * (float) Math.sin(2.0F * phase);
            OpenMatrix4f torso = about(rig.jointOrigin(JointTable.TORSO), SYNTH_LEAN, bob);
            poses[JointTable.TORSO] = torso;
            poses[JointTable.CHEST] = OpenMatrix4f.mul(torso,
                    about(rig.jointOrigin(JointTable.CHEST),
                            SYNTH_LEAN * 0.55F + 2.5F * (float) Math.sin(2.0F * phase), bob * 0.5F),
                    new OpenMatrix4f());
            poses[JointTable.HEAD] = OpenMatrix4f.mul(poses[JointTable.CHEST],
                    about(rig.jointOrigin(JointTable.HEAD),
                            -SYNTH_LEAN * 0.45F + 3.5F * (float) Math.sin(2.0F * phase + 1.0F),
                            0.0F), new OpenMatrix4f());
            OpenMatrix4f thighRight = OpenMatrix4f.mul(torso,
                    about(rig.jointOrigin(JointTable.THIGH_R),
                            SYNTH_STRIDE * (float) Math.sin(phase), 0.0F), new OpenMatrix4f());
            OpenMatrix4f thighLeft = OpenMatrix4f.mul(torso,
                    about(rig.jointOrigin(JointTable.THIGH_L),
                            SYNTH_STRIDE * (float) Math.sin(phase + Math.PI), 0.0F),
                    new OpenMatrix4f());
            poses[JointTable.THIGH_R] = thighRight;
            poses[JointTable.THIGH_L] = thighLeft;
            poses[JointTable.LEG_R] = OpenMatrix4f.mul(thighRight,
                    about(rig.jointOrigin(JointTable.LEG_R),
                            SYNTH_KNEE * (float) Math.sin(phase + 2.0F), 0.0F), new OpenMatrix4f());
            poses[JointTable.LEG_L] = OpenMatrix4f.mul(thighLeft,
                    about(rig.jointOrigin(JointTable.LEG_L),
                            SYNTH_KNEE * (float) Math.sin(phase + Math.PI + 2.0F), 0.0F),
                    new OpenMatrix4f());
        }

        @Override
        public OpenMatrix4f toOriginOf(int joint) {
            return rig.toOriginOf(joint);
        }

        @Override
        public OpenMatrix4f poseOf(int joint) {
            // about() supplies a deformation. Both body.update and the skinning path expect
            // pose matrices and multiply them by toOrigin themselves.
            return joint >= 0 && joint < poses.length
                    ? OpenMatrix4f.mul(poses[joint], rig.restWorldOf(joint), null) : IDENTITY;
        }
    }

    // ------------------------------------------------------------------
    // Geometry helpers
    // ------------------------------------------------------------------

    /** The joint's origin under the pose, or the zero vector when the pose has no such joint. */
    private static Vector3f originOfJoint(YsmMeshSecondaryMotion.PoseSource pose, int joint) {
        OpenMatrix4f world = pose.poseOf(joint);
        return world == null ? new Vector3f() : new Vector3f(world.m30, world.m31, world.m32);
    }

    /** The joint's origin as the skinning draws it: {@code pose x toOrigin} applied to the origin. */
    private static Vector3f originOf(YsmLegSkirtCollisionProbeTest.Rig rig,
                                     YsmMeshSecondaryMotion.PoseSource pose, int joint) {
        OpenMatrix4f world = pose.poseOf(joint);
        if (world == null) {
            return rig.jointOrigin(joint);
        }
        OpenMatrix4f toOrigin = pose.toOriginOf(joint);
        if (toOrigin == null) {
            return new Vector3f(world.m30, world.m31, world.m32);
        }
        OpenMatrix4f skin = OpenMatrix4f.mul(world, toOrigin, null);
        return new Vector3f(skin.m30, skin.m31, skin.m32);
    }

    /** The model's own forward, carried into the frame the clip draws: the root's turn only. */
    private static Vector3f forwardOf(YsmLegSkirtCollisionProbeTest.Rig rig,
                                      YsmMeshSecondaryMotion.PoseSource pose) {
        OpenMatrix4f world = pose.poseOf(JointTable.ROOT);
        if (world == null) {
            return new Vector3f(FORWARD);
        }
        Vector3f out = new Vector3f(world.m20, world.m21, world.m22);
        if (out.lengthSquared() < 1.0E-9F) {
            return new Vector3f(FORWARD);
        }
        return out.normalize();
    }

    /** The bind-pose leg axis, as {hip, knee, ankle} in the mesh frame. */
    private static float[] legAxis(YsmLegSkirtCollisionProbeTest.Rig rig) {
        Vector3f thigh = rig.jointOrigin(JointTable.THIGH_R);
        Vector3f leg = rig.jointOrigin(JointTable.LEG_R);
        return new float[]{thigh.x, thigh.y, thigh.z, leg.x, leg.y, leg.z};
    }

    /**
     * The rotation about the given lateral axis that takes the rest axis to the posed one, in
     * degrees, positive when the limb swings to the model's <b>back</b> (+Z).
     *
     * <p>Both arguments are copied before anything is normalized: the first version normalized the
     * second in place, so when a caller passed the same vector twice the cross product was taken
     * against a unit vector and the reported swing was the angle between the axis and its own
     * normalized copy - 0, or 180, or nonsense. A measurement helper that silently corrupts its
     * own input is worse than one that is missing, so the copies are explicit.
     */
    private static float signedAngle(Vector3f rest, Vector3f posed) {
        return signedAngle(rest, posed, new Vector3f(1.0F, 0.0F, 0.0F));
    }

    private static float signedAngle(Vector3f rest, Vector3f posed, Vector3f lateral) {
        Vector3f a = new Vector3f(rest);
        Vector3f b = new Vector3f(posed);
        if (a.lengthSquared() < 1.0E-9F || b.lengthSquared() < 1.0E-9F) {
            return 0.0F;
        }
        a.normalize();
        b.normalize();
        Vector3f axis = new Vector3f(a).cross(b);
        float sine = axis.dot(lateral);
        float cosine = a.dot(b);
        return (float) Math.toDegrees(Math.atan2(sine, cosine));
    }

    /**
     * How far the pose has turned a limb's own geometry away from the model's up axis, in the
     * sagittal plane, in degrees - positive towards the model's back (+Z).
     *
     * <p>Read from the joint's <b>deformation</b>, which is the matrix Epic Fight skins that
     * joint's geometry with, so it is exactly the rotation the leg is drawn with. At the bind pose
     * the deformation is the identity and this is zero by construction.
     */
    private static float swingOf(YsmLegSkirtCollisionProbeTest.Rig rig,
                                 YsmMeshSecondaryMotion.PoseSource pose, int joint,
                                 Vector3f forward, Vector3f lateral) {
        OpenMatrix4f deformation = rig.deformationFor(pose, joint);
        if (deformation == null) {
            return 0.0F;
        }
        Vector3f up = YsmMeshSecondaryMotion.transformDirection(deformation,
                new Vector3f(0.0F, 1.0F, 0.0F), new Vector3f());
        Vector3f upRest = new Vector3f(0.0F, 1.0F, 0.0F);
        if (up.lengthSquared() < 1.0E-9F) {
            return 0.0F;
        }
        up.normalize();
        Vector3f axis = new Vector3f(upRest).cross(up);
        float sine = axis.dot(lateral);
        float cosine = upRest.dot(up);
        return (float) Math.toDegrees(Math.atan2(sine, cosine));
    }

    /**
     * The joints' bind-pose world matrices, for placing the volumes before the first frame.
     */
    private static OpenMatrix4f[] bindPoseMatrices(YsmLegSkirtCollisionProbeTest.Rig rig) {
        OpenMatrix4f[] out = new OpenMatrix4f[JointTable.COUNT];
        for (int joint = 0; joint < out.length; joint++) {
            Joint skeleton = rig.jointById(joint);
            out[joint] = skeleton == null ? null : rig.restWorldOf(joint);
        }
        return out;
    }

    private static float penetration(List<Vector3f> drawn, List<float[]> capsules) {
        float deepest = 0;
        for (float[] c : capsules) {
            for (Vector3f p : drawn) {
                float distance = YsmBodyColliders.distanceToSegment(p.x, p.y, p.z,
                        c[0], c[1], c[2], c[4], c[5], c[6]);
                deepest = Math.max(deepest, c[7] - distance);
            }
        }
        return deepest;
    }

    private static boolean limb(int joint) {
        return joint == JointTable.THIGH_R || joint == JointTable.THIGH_L
                || joint == JointTable.LEG_R || joint == JointTable.LEG_L;
    }

    /**
     * Scale the actual bind capsules without fitting a new axis, reapplying the radius clamp,
     * or dropping all the other colliders. Keep this artificial operation out of production.
     */
    private static YsmBodyColliders grownLimbColliders(YsmLegSkirtCollisionProbeTest.Rig rig,
                                                       float scale) throws ReflectiveOperationException {
        var original = rig.colliders().forEntity();
        var field = YsmBodyColliders.class.getDeclaredField("bindVolumes");
        field.setAccessible(true);
        var bindings = (List<?>) field.get(original);
        List<Object> volumes = new ArrayList<>();
        for (int i = 0; i < bindings.size(); i++) {
            Object volume = bindings.get(i);
            if (limb(original.jointOf(i))) {
                var type = volume.getClass();
                var fields = type.getRecordComponents();
                var values = new Object[fields.length];
                var signature = new Class<?>[fields.length];
                for (int k = 0; k < fields.length; k++) {
                    var accessor = fields[k].getAccessor();
                    accessor.setAccessible(true);
                    signature[k] = fields[k].getType();
                    values[k] = accessor.invoke(volume);
                    if (fields[k].getName().equals("halfLength") || fields[k].getName().equals("radius")) {
                        values[k] = (float) values[k] * scale;
                    }
                }
                var ctor = type.getDeclaredConstructor(signature);
                ctor.setAccessible(true);
                volume = ctor.newInstance(values);
            }
            volumes.add(volume);
        }
        var ctor = YsmBodyColliders.class.getDeclaredConstructor(List.class);
        ctor.setAccessible(true);
        var result = ctor.newInstance(List.copyOf(volumes));
        assertEquals(original.count(), result.count());
        for (int i = 0; i < result.count(); i++) {
            assertEquals(original.jointOf(i), result.jointOf(i));
            float factor = limb(original.jointOf(i)) ? scale : 1.0F;
            float[] a = original.resolvedVolume(i), b = result.resolvedVolume(i);
            assertEquals(a[7] * factor, b[7], 1.0E-6F);
            for (int j = 0; j < 3; j++) {
                assertEquals(a[j] + a[j + 4], b[j] + b[j + 4], 1.0E-6F, "capsule midpoint");
                assertEquals((a[j + 4] - a[j]) * factor, b[j + 4] - b[j], 1.0E-6F, "capsule axis");
            }
        }
        return result;
    }

    private static Map<String, Run> sortedByKey(Map<String, Run> runs) {
        Map<String, Run> out = new LinkedHashMap<>();
        List<String> keys = new ArrayList<>(runs.keySet());
        keys.sort(String::compareTo);
        for (String key : keys) {
            out.put(key, runs.get(key));
        }
        return out;
    }

    /**
     * Asserts the rig the measurement stands on: the armature's joints must sit where the model's
     * own geometry puts them. A bone tree whose thigh and shin collapsed onto one origin silently
     * turns every leg direction into a zero vector, which reads as "the leg never moves" rather
     * than as a bug - and that is exactly what it did on the first run of this probe.
     *
     * <p>Epic Fight's own biped deliberately puts {@code Knee_R} on top of {@code Leg_R} (they are
     * siblings under the thigh in {@code biped.json}, and only {@code Leg_R} carries geometry), so
     * the pairs checked here are the ones a limb direction is actually measured between.
     */
    private static void assertRigSanity(YsmLegSkirtCollisionProbeTest.Rig rig) {
        for (int[] pair : new int[][]{{JointTable.THIGH_R, JointTable.LEG_R},
                {JointTable.THIGH_L, JointTable.LEG_L}}) {
            float span = rig.jointOrigin(pair[0]).distance(rig.jointOrigin(pair[1]));
            assertTrue(span > 0.15F && span < 0.75F, "the bind armature puts "
                    + JointTable.nameOf(pair[0]) + " and " + JointTable.nameOf(pair[1]) + " "
                    + span + " blocks apart, which is not a leg");
        }
    }

    /** The model's own lateral axis in the frame the clip draws, from its own forward. */
    private static Vector3f lateralOf(Vector3f forward) {
        Vector3f lateral = new Vector3f(forward).cross(0.0F, 1.0F, 0.0F);
        if (lateral.lengthSquared() < 1.0E-9F) {
            return new Vector3f(1.0F, 0.0F, 0.0F);
        }
        return lateral.normalize();
    }

    private static String legName(int joint) {
        switch (joint) {
            case 1:
                return "Thigh_R";
            case 4:
                return "Thigh_L";
            case 2:
                return "Leg_R";
            case 5:
                return "Leg_L";
            case 3:
                return "Knee_R";
            case 6:
                return "Knee_L";
            default:
                return "-";
        }
    }

    // ------------------------------------------------------------------
    // The report
    // ------------------------------------------------------------------

    private static String clipReport(Map<String, EfClipReplay> clips) {
        StringBuilder out = new StringBuilder();
        out.append("## 0. The clips, as loaded\n\n")
                .append("| clip | tracks | duration | replay frames |\n|---|---|---|---|\n");
        for (Map.Entry<String, EfClipReplay> entry : clips.entrySet()) {
            EfClipReplay animation = entry.getValue();
            out.append("| ").append(entry.getKey()).append(" (`").append(animation.path)
                    .append("`) | ").append(animation.joints()).append(" joints | ")
                    .append(fmt(animation.duration())).append(" s | ")
                    .append(animation.frames(FRAMES, DT)).append(" |\n");
        }
        out.append('\n');
        return out.toString();
    }

    private static String runSection(State state, Run run) {
        StringBuilder out = new StringBuilder();
        out.append("## ").append(state.name()).append("\n\n")
                .append("`skin` is the least distance between the panel's drawn vertices and the ")
                .append("drawn leg vertices. Depth is the reduction in minimum vertex distance ")
                .append("relative to bind pose. The winning pairs may differ. This metric alone ")
                .append("cannot prove triangle intersection. Wire is the deepest penetration ")
                .append("into a thigh or lower-leg capsule, the previous ")
                .append("round's metric. `leg` is the limb the closest pair belongs to; `back` counts ")
                .append("the measured frames in which the closest pair is on the far side of the leg ")
                .append("from the body's forward. All lengths in blocks.\n\n")
                .append("| panel | skin | depth | wire | leg | frames with a pair behind | frames |\n")
                .append("|---|---|---|---|---|---|---|\n");
        List<Map.Entry<String, Panel>> rows = new ArrayList<>(run.panels.entrySet());
        rows.sort((a, b) -> Float.compare(b.getValue().skinDepth, a.getValue().skinDepth));
        for (Map.Entry<String, Panel> entry : rows) {
            Panel panel = entry.getValue();
            if (panel.frames == 0) {
                continue;
            }
            out.append("| `").append(entry.getKey()).append("` | ").append(fmt(panel.skinMin))
                    .append(" | ").append(fmt(panel.skinDepth)).append(" | ")
                    .append(fmt(panel.wireDepth)).append(" | ").append(panel.leg).append(" | ")
                    .append(panel.behindFrames).append(" | ").append(panel.frames).append(" |\n");
        }
        out.append("\n**Thigh swing**: ").append(fmt(run.thighSwingDeg))
                .append(" deg about the model's lateral axis (").append(fmt(run.thighFrontDeg))
                .append(" deg forward, ").append(fmt(run.thighBackDeg))
                .append(" deg back); knee ").append(fmt(run.kneeSwingDeg))
                .append(" deg. **Deepest wire penetration**: ")
                .append(fmt(run.worstWire)).append(" (").append(run.worstWirePanel)
                .append("). **Closest the two meshes ever come**: ").append(fmt(run.worstSkin))
                .append(" (`").append(run.worstSkinPanel).append("` against ").append(run.worstSkinLeg)
                .append(", frame ").append(run.worstSkinFrame).append(").\n\n");
        out.append("Panel vertices checked against CPU skinning: ").append(run.verticesChecked).append(". ");
        if (state == EF_RUN || state == EF_FALL) {
            out.append("Reversed-order control: clearance loss ").append(fmt(run.reversedDepth))
                    .append(", maximum vertex error ").append(fmt(run.maxOrderError)).append(" blocks.");
        }
        out.append("\n\n");
        return out.toString();
    }

    private static String comparison(Map<String, Run> runs) {
        StringBuilder out = new StringBuilder();
        out.append("## The same number across the states\n\n")
                .append("Every state through the same loop and the same metric. `closest` is the ")
                .append("least distance the drawn skirt's own vertices ever came to the drawn leg's ")
                .append("own vertices; `deepest` is the largest reduction of the ")
                .append("bind clearance; `wire` is the shipped capsules' deepest penetration; `turn` ")
                .append("is the most the collision response moved any piece in any one frame. ")
                .append("`wire'` is the same penetration with the volumes placed the other way - ")
                .append("each cap centre mapped through `pose x toOrigin` as a point, which is the ")
                .append("code the previous round used; the two placements must agree, and where they ")
                .append("do not, this round says so rather than quoting either.\n\n")
                .append("| state | closest skirt-leg pair | deepest panel | depth | wire | wire' | turn | thigh swing |\n")
                .append("|---|---|---|---|---|---|---|---|\n");
        for (Map.Entry<String, Run> entry : runs.entrySet()) {
            Run run = entry.getValue();
            out.append("| ").append(entry.getKey()).append(" | ").append(fmt(run.worstSkin))
                    .append(" (`").append(run.worstSkinPanel).append("`, ")
                    .append(run.worstSkinLeg).append(") | ").append(deepestPanel(run))
                    .append(" | ").append(fmt(run.worstSkinDepth)).append(" | ")
                    .append(fmt(run.worstWire)).append(" | ")
                    .append(fmt(run.worstWireByDeformation)).append(" | ")
                    .append(fmt(run.worstTurn))
                    .append(" | ").append(fmt(run.thighSwingDeg))
                    .append(" deg |\n");
        }
        out.append('\n');
        return out.toString();
    }

    /** The volumes the model ships, against the leg the model draws. */
    private static String colliderShapeReport(YsmLegSkirtCollisionProbeTest.Rig rig) {
        StringBuilder out = new StringBuilder();
        out.append("## 1. The collider the shape rule builds, against the leg the model draws\n\n")
                .append("`shipped` is `YsmBodyColliders` on this model's own limb geometry in bind ")
                .append("space - what the frame path places every frame. `span` is the capsule's ")
                .append("cap-centre distance, `tube r` its radius; `limb span` is the extent of the ")
                .append("limb's own drawn geometry through its centre, so a collider far shorter ")
                .append("than that covers only part of the leg. The radius is the rule's 85th ")
                .append("percentile of the perpendicular distances and the cap centres are pulled in ")
                .append("by it, so the volume is inside the limb <b>by construction</b>: feeding the ")
                .append("rule the drawn leg's own vertices returns these same numbers, which is why ")
                .append("the experiment below sizes the tube by hand instead.\n\n")
                .append("| joint | end0 | end1 | span | tube r | limb span | vertices |\n")
                .append("|---|---|---|---|---|---|---|\n");
        for (int joint : new int[]{JointTable.THIGH_R, JointTable.THIGH_L,
                JointTable.LEG_R, JointTable.LEG_L}) {
            appendShape(out, rig.colliders(), joint);
            List<Vector3f> part = rig.legPose.get(joint);
            out.append("| ").append(JointTable.nameOf(joint)).append(" | limb geometry | - | ")
                    .append(fmt(part == null ? Float.NaN : extent(part))).append(" | - | ")
                    .append(fmt(legRadius(rig, joint))).append(" | ")
                    .append(part == null ? "-" : String.valueOf(part.size() / 2)).append(" |\n");
        }
        out.append('\n');
        return out.toString();
    }

    /** How far the limb's own drawn geometry reaches from the joint-to-joint axis, blocks. */
    private static float legRadius(YsmLegSkirtCollisionProbeTest.Rig rig, int joint) {
        List<Vector3f> part = rig.legPose.get(joint);
        if (part == null || part.isEmpty()) {
            return Float.NaN;
        }
        int below = joint == JointTable.THIGH_R ? JointTable.LEG_R
                : joint == JointTable.THIGH_L ? JointTable.LEG_L : -1;
        Vector3f origin = rig.jointOrigin(joint);
        Vector3f axis = below >= 0
                ? new Vector3f(rig.jointOrigin(below)).sub(origin) : new Vector3f(0.0F, -1.0F, 0.0F);
        if (axis.lengthSquared() < 1.0E-9F) {
            return Float.NaN;
        }
        axis.normalize();
        float farthest = 0.0F;
        Vector3f offset = new Vector3f();
        for (Vector3f vertex : part) {
            offset.set(vertex).sub(origin);
            float along = offset.dot(axis);
            farthest = Math.max(farthest, (float) Math.sqrt(Math.max(0.0F,
                    offset.lengthSquared() - along * along)));
        }
        return farthest;
    }

    private static void appendShape(StringBuilder out, YsmBodyColliders colliders, int joint) {
        if (colliders == null) {
            return;
        }
        for (int i = 0; i < colliders.count(); i++) {
            if (colliders.jointOf(i) != joint) {
                continue;
            }
            float[] v = colliders.resolvedVolume(i);
            Vector3f end0 = new Vector3f(v[0], v[1], v[2]);
            Vector3f end1 = new Vector3f(v[4], v[5], v[6]);
            out.append("| ").append(JointTable.nameOf(joint)).append(" | ").append(fmtVec(end0))
                    .append(" | ").append(fmtVec(end1)).append(" | ")
                    .append(fmt(end0.distance(end1))).append(" | ").append(fmt(v[7]))
                    .append(" | | |\n");
        }
    }

    /** The longest extent of a vertex cloud through its own centre. */
    private static float extent(List<Vector3f> points) {
        Vector3f centre = new Vector3f();
        for (Vector3f point : points) {
            centre.add(point);
        }
        centre.div(points.size());
        float farthest = 0.0F;
        for (Vector3f point : points) {
            farthest = Math.max(farthest, centre.distance(point) * 2.0F);
        }
        return farthest;
    }

    private static String experimentSection(State state, YsmLegSkirtCollisionProbeTest.Rig rig,
                                            Map<String, Run> sized, Run shipped) {
        StringBuilder out = new StringBuilder();
        out.append("## The fix experiment: ").append(state.name())
                .append(", the limb collider grown by a factor\n\n")
                .append("The same clip, the same frame loop, the same model - the only change is ")
                .append("the size of the four limb capsules, which keep the shipped volume's own ")
                .append("centre and axis. Only their radii and cap-centre spans are multiplied. ")
                .append("These experimental radii may exceed the production fitting limit. ")
                .append("1x must reproduce the shipped results. A change in capsule contact alone ")
                .append("does not establish a change in visible clipping.\n\n")
                .append("| joint | shipped span / r | 1x | 1.5x | 2x | drawn limb span / r |\n")
                .append("|---|---|---|---|---|---|\n");
        for (int joint : new int[]{JointTable.THIGH_R, JointTable.LEG_R}) {
            out.append("| ").append(JointTable.nameOf(joint)).append(" | ")
                    .append(shapeOf(rig.colliders(), joint)).append(" | ");
            for (Run run : sized.values()) {
                out.append(shapeOf(run.colliders, joint)).append(" | ");
            }
            out.append(fmt(extent(rig.legPose.get(joint)))).append(" / ")
                    .append(fmt(legRadius(rig, joint))).append(" |\n");
        }
        out.append("\n| measurement | shipped collider | 1x | 1.5x | 2x |\n")
                .append("|---|---|---|---|---|\n")
                .append("| closest skirt-leg pair | ").append(fmt(shipped.worstSkin)).append(" | ");
        for (Run run : sized.values()) {
            out.append(fmt(run.worstSkin)).append(" | ");
        }
        out.append("\n| maximum loss of bind clearance | ").append(fmt(shipped.worstSkinDepth))
                .append(" | ");
        for (Run run : sized.values()) {
            out.append(fmt(run.worstSkinDepth)).append(" | ");
        }
        out.append("\n| deepest capsule penetration | ").append(fmt(shipped.worstWire)).append(" | ");
        for (Run run : sized.values()) {
            out.append(fmt(run.worstWire)).append(" | ");
        }
        out.append("\n| most the response moved a piece, blocks | ").append(fmt(shipped.worstTurn))
                .append(" | ");
        for (Run run : sized.values()) {
            out.append(fmt(run.worstTurn)).append(" | ");
        }
        out.append("\n| pieces the response touched at all | ").append(touched(shipped)).append(" | ");
        for (Run run : sized.values()) {
            out.append(touched(run)).append(" | ");
        }
        out.append("\n| panels with at least one volume skipped | ").append(skipped(shipped)).append(" | ");
        for (Run run : sized.values()) {
            out.append(skipped(run)).append(" | ");
        }
        out.append("\n\n");
        return out.toString();
    }

    private static String skipped(Run run) {
        return run.skippedPieces + " of " + run.panels.size();
    }

    private static String shapeOf(YsmBodyColliders colliders, int joint) {
        if (colliders == null) {
            return "-";
        }
        for (int i = 0; i < colliders.count(); i++) {
            if (colliders.jointOf(i) != joint) {
                continue;
            }
            float[] v = colliders.resolvedVolume(i);
            return fmt(new Vector3f(v[0], v[1], v[2]).distance(new Vector3f(v[4], v[5], v[6])))
                    + " / " + fmt(v[7]);
        }
        return "-";
    }

    private static String touched(Run run) {
        int count = 0;
        for (Panel panel : run.panels.values()) {
            if (panel.contactTurn > 1.0E-5F) {
                count++;
            }
        }
        return count + " of " + run.panels.size();
    }

    private static String deepestPanel(Run run) {
        String worst = "-";
        float depth = 0.0F;
        for (Map.Entry<String, Panel> entry : run.panels.entrySet()) {
            if (entry.getValue().skinDepth > depth) {
                depth = entry.getValue().skinDepth;
                worst = "`" + entry.getKey() + "` (" + entry.getValue().leg + ")";
            }
        }
        return worst;
    }

    private static String panelBindings(YsmLegSkirtCollisionProbeTest.Rig rig) {
        StringBuilder out = new StringBuilder();
        out.append("## Panel bindings from the converted model\n\n")
                .append("| panel | joint | parent piece |\n|---|---|---|\n");
        for (YsmLegSkirtCollisionProbeTest.Segment segment : rig.segments) {
            if (!isPanel(segment.name)) {
                continue;
            }
            out.append("| `").append(segment.name).append("` | ")
                    .append(JointTable.nameOf(segment.joint)).append(" (").append(segment.joint)
                    .append(") | ")
                    .append(segment.parent < 0 ? "-" : "`" + rig.segments.get(segment.parent).name + "`")
                    .append(" |\n");
        }
        out.append('\n');
        return out.toString();
    }

    private static boolean isPanel(String name) {
        for (String panel : PANELS) {
            if (panel.equals(name)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Resources
    // ------------------------------------------------------------------

    private static byte[] resourceBytes(String path) throws IOException {
        try (InputStream stream = YsmEfSkirtClipProbeTest.class.getResourceAsStream(path)) {
            assertTrue(stream != null, "the bundled resource " + path + " is not on the test classpath");
            return stream.readAllBytes();
        }
    }

    private static String sha256Of(byte[] bytes) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder out = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                out.append(String.format("%02X", value));
            }
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static Path convertedPackRoot() {
        String property = System.getProperty(YsmModelPackage.CONFIG_ROOT_PROPERTY);
        if (property == null || property.isBlank()) {
            property = System.getenv(YsmModelPackage.CONFIG_ROOT_ENV);
        }
        if (property == null || property.isBlank()) {
            return null;
        }
        Path root = Paths.get(property).toAbsolutePath();
        Path pack = root.getParent().resolve("ysm_epicfight_compat").resolve("resourcepack")
                .resolve("assets").resolve("ysm_epicfight_compat");
        return Files.isDirectory(pack.resolve("ysm_runtime/entity")) ? pack : null;
    }

    private static String fmt(float value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    private static String fmtVec(Vector3f value) {
        return value == null ? "null" : String.format(Locale.ROOT, "(%.3f,%.3f,%.3f)",
                value.x, value.y, value.z);
    }

    private static float degreesOf(OpenMatrix4f matrix) {
        if (matrix == null) {
            return Float.NaN;
        }
        Quaternionf quaternion = new Quaternionf();
        float m00 = matrix.m00;
        float m01 = matrix.m01;
        float m02 = matrix.m02;
        float m10 = matrix.m10;
        float m11 = matrix.m11;
        float m12 = matrix.m12;
        float m20 = matrix.m20;
        float m21 = matrix.m21;
        float m22 = matrix.m22;
        float trace = m00 + m11 + m22;
        if (trace > 0.0F) {
            float s = (float) Math.sqrt(trace + 1.0F) * 2.0F;
            quaternion.set((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, 0.25F * s);
        } else if (m00 > m11 && m00 > m22) {
            float s = (float) Math.sqrt(1.0F + m00 - m11 - m22) * 2.0F;
            quaternion.set(0.25F * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s);
        } else if (m11 > m22) {
            float s = (float) Math.sqrt(1.0F + m11 - m00 - m22) * 2.0F;
            quaternion.set((m01 + m10) / s, 0.25F * s, (m12 + m21) / s, (m02 - m20) / s);
        } else {
            float s = (float) Math.sqrt(1.0F + m22 - m00 - m11) * 2.0F;
            quaternion.set((m02 + m20) / s, (m12 + m21) / s, 0.25F * s, (m10 - m01) / s);
        }
        quaternion.normalize();
        return (float) Math.toDegrees(quaternion.angle());
    }
}
