package com.ysmef.compat.ysm;

import com.ysmef.compat.ysm.YSMGeoModel.Bone;
import com.ysmef.compat.ysm.YSMGeoModel.Quad;
import org.joml.Vector3f;

import java.util.HashMap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reader for YSM's modern binary model format (format >= 16, produced by
 * YsmFileCrypto decryption of .ysm packages).
 *
 * Faithfully skips sections that are irrelevant to mesh conversion (sounds,
 * functions, languages, sub-entities, animations, animation controllers) while
 * extracting:
 * - the main entity geometry (bones with pre-baked faces, see YSM's
 *   YSMBinaryDeserializer / YSMFolderDeserializer)
 * - the texture table (name -> PNG data)
 * - model properties (width/height scale, default texture name)
 *
 * All multi-byte numbers are little-endian (matching the C++ YSM writer and
 * OpenYSM's YSMByteBuf); varints are standard LEB128.
 */
public class YsmBinaryReader {

    /**
     * Build from a decrypted .ysm binary package (YsmBinaryReader output).
     * Binary faces are already in the same bind-ready form as parsed quads:
     * positions/normals pre-baked with cube rotations, UVs normalized.
     * Bone pivots are in bedrock units (1/16 block) with x negated; rotations
     * are radians with x/y negated, matching the JSON path conventions.
     */
    private static YSMGeoModel convertGeometry(BinaryModel binary) {
        YSMGeoModel model = new YSMGeoModel();
        Map<String, Bone> byName = new HashMap<>();
        for (BinaryBone binaryBone : binary.mainBones) {
            Bone bone = new Bone();
            bone.name = binaryBone.name;
            bone.pivotX = binaryBone.pivotX / 16.0f;
            bone.pivotY = binaryBone.pivotY / 16.0f;
            bone.pivotZ = binaryBone.pivotZ / 16.0f;
            bone.rotX = binaryBone.rotX;
            bone.rotY = binaryBone.rotY;
            bone.rotZ = binaryBone.rotZ;

            for (BinaryFace binaryFace : binaryBone.faces) {
                Vector3f[] positions = new Vector3f[4];
                float[][] uvs = new float[4][2];
                for (int i = 0; i < 4; i++) {
                    positions[i] = new Vector3f(binaryFace.px[i], binaryFace.py[i], binaryFace.pz[i]);
                    uvs[i] = new float[]{binaryFace.u[i], binaryFace.v[i]};
                }
                bone.quads.add(new Quad(positions, uvs, new Vector3f(binaryFace.nx, binaryFace.ny, binaryFace.nz)));
            }
            if (byName.containsKey(bone.name)) {
                throw new IllegalStateException("duplicate bone name in binary geometry: " + bone.name);
            }
            byName.put(bone.name, bone);
            model.bonesByName.put(bone.name, bone);
        }

        for (BinaryBone binaryBone : binary.mainBones) {
            Bone bone = byName.get(binaryBone.name);
            Bone parent = binaryBone.parentName.isEmpty() ? null : byName.get(binaryBone.parentName);
            if (parent != null) {
                bone.parent = parent;
                parent.children.add(bone);
            } else {
                model.topLevelBones.add(bone);
            }
        }

        // Reject cyclic/deep parent chains before the recursive geometry walkers run.
        for (Bone bone : model.bonesByName.values()) {
            int depth = 0;
            java.util.Set<Bone> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Bone current = bone; current != null; current = current.parent) {
                if (!seen.add(current)) {
                    throw new IllegalStateException("cyclic bone hierarchy in binary geometry at '" + current.name + "'");
                }
                if (++depth > YSMGeoModel.MAX_BONE_DEPTH) {
                    throw new IllegalStateException(
                            "bone hierarchy deeper than " + YSMGeoModel.MAX_BONE_DEPTH + " in binary geometry");
                }
            }
        }
        return model;
    }

    public static class BinaryModel implements YSMGeoModel.BinaryGeometry {
        @Override
        public YSMGeoModel toGeometry() {
            return convertGeometry(this);
        }

        public final List<BinaryBone> mainBones = new ArrayList<>();
        public final Map<String, byte[]> textures = new LinkedHashMap<>();
        public final Map<String, int[]> textureInfo = new LinkedHashMap<>();
        /** Runtime-relevant animations (parallel loops, locomotion states, hold/use overlays). */
        public final Map<String, com.ysmef.compat.ysm.script.ScriptAnim> animations = new LinkedHashMap<>();
        /** Every parsed animation, including the wheel-selectable "extra" animations. */
        public final Map<String, com.ysmef.compat.ysm.script.ScriptAnim> allAnimations = new LinkedHashMap<>();
        /**
         * Animation controllers: controller name -&gt; every animation name its states
         * play, in read order.
         *
         * <p>Kept because the controller is where a YSM author states which animation is
         * the model's physics animation (the bundled default controller plays
         * {@code Hair_Physics} from {@code player.pre_parallel_0}), and that binding is
         * the only naming-independent way to find the physics-driven bones - see
         * {@link YsmPhysicsBinding}.
         */
        public final Map<String, List<String>> animationControllers = new LinkedHashMap<>();
        /**
         * The main entity's controllers as state machines (states, played animations and
         * transition conditions), for the variant controllers battle mode settles statically.
         */
        public final List<com.ysmef.compat.ysm.script.ScriptController> controllers = new ArrayList<>();
        /**
         * Wheel-selectable extra animations parsed from model properties
         * (animation name -> description / empty string).
         */
        public final Map<String, String> extraAnimations = new LinkedHashMap<>();
        public float widthScale = 0.7f;
        public float heightScale = 0.7f;
        public String defaultTexture = "";
        public float textureWidth = 64;
        public float textureHeight = 64;
    }

    public static class BinaryBone {
        public String name;
        public String parentName;
        public final List<BinaryFace> faces = new ArrayList<>();
        public float pivotX, pivotY, pivotZ;
        public float rotX, rotY, rotZ;
    }

    public static class BinaryFace {
        public float nx, ny, nz;
        public final float[] px = new float[4];
        public final float[] py = new float[4];
        public final float[] pz = new float[4];
        public final float[] u = new float[4];
        public final float[] v = new float[4];
    }

    public static BinaryModel read(byte[] data) {
        Reader r = new Reader(data);
        int format = (int) r.readDword();
        if (format < 4) {
            return readLegacyV1(r, format);
        } else if (format <= 15) {
            return readLegacyV15(r, format);
        }
        return readModern(r, format);
    }

    private static BinaryModel readLegacyV1(Reader r, int format) {
        BinaryModel model = new BinaryModel();

        int unknownNeedSkipBytes = r.readVarInt();
        r.skipBytes(unknownNeedSkipBytes);

        int modelCount = r.readVarInt();
        for (int i = 0; i < modelCount; ++i) {
            int modelId = r.readVarInt();
            int unknownMustBeOneFlag = r.readVarInt();
            if (unknownMustBeOneFlag != 1) throw new IllegalStateException("Expected 1");
            List<BinaryBone> bones = readGeometry(r);
            if (modelId == 1) {
                model.mainBones.addAll(bones);
            }
        }

        int animationBlobCount = r.readVarInt();
        for (int i = 0; i < animationBlobCount; ++i) {
            r.readVarInt();
            int unknownPadding = r.readVarInt();
            if (unknownPadding != 1) throw new IllegalStateException("Expected 1");
            readAnimations(r, format, model.allAnimations);
        }

        int customTextureCount = r.readVarInt();
        for (int i = 0; i < customTextureCount; ++i) {
            String name = r.readString();
            if (format < 4) {
                int unknownFormatFlag = r.readVarInt();
                if (unknownFormatFlag != 0x01) throw new IllegalStateException("Expected 0x01");
            }
            byte[] texData = r.readByteArray();
            int texWidth = r.readVarInt();
            int texHeight = r.readVarInt();
            model.textures.put(name, texData);
            model.textureInfo.put(name, new int[]{texWidth, texHeight, -1});
        }

        int modelTableSize = r.readVarInt();
        for (int i = 0; i < modelTableSize; ++i) {
            r.readVarInt();
            r.readString();
        }

        int animationTableSize = r.readVarInt();
        for (int i = 0; i < animationTableSize; ++i) {
            r.readVarInt();
            r.readString();
        }

        int textureTableSize = r.readVarInt();
        for (int i = 0; i < textureTableSize; ++i) {
            r.readString();
            r.readString();
        }

        r.readString();
        copyRuntimeAnimations(model);
        return model;
    }

    private static BinaryModel readLegacyV15(Reader r, int format) {
        BinaryModel model = new BinaryModel();

        int unknownNeedSkipBytes = r.readVarInt();
        r.skipBytes(unknownNeedSkipBytes);

        int modelCount = r.readVarInt();
        for (int i = 0; i < modelCount; ++i) {
            int modelId = r.readVarInt();
            int unknownPadding = r.readVarInt();
            if (unknownPadding != 1) throw new IllegalStateException("Expected 1");
            List<BinaryBone> bones = readGeometry(r);
            if (modelId == 1) {
                model.mainBones.addAll(bones);
            }
        }

        int animationBlobCount = r.readVarInt();
        for (int i = 0; i < animationBlobCount; ++i) {
            r.readVarInt();
            int unknownPadding = r.readVarInt();
            if (unknownPadding != 1) throw new IllegalStateException("Expected 1");
            readAnimations(r, format, model.allAnimations);
        }

        if (format > 9) {
            readAnimationControllers(r, format, false, model.animationControllers, model.controllers);
            int animationControllerTableSize = r.readVarInt();
            for (int i = 0; i < animationControllerTableSize; ++i) {
                r.readString();
                r.readString();
            }
        }

        int customTextureCount = r.readVarInt();
        for (int i = 0; i < customTextureCount; ++i) {
            String name = r.readString();
            byte[] texData = r.readByteArray();
            int texWidth = r.readVarInt();
            int texHeight = r.readVarInt();
            int subTextureSize = r.readVarInt();
            for (int j = 0; j < subTextureSize; ++j) {
                r.readVarInt();
                r.readByteArray();
                r.readVarInt();
                r.readVarInt();
            }
            model.textures.put(name, texData);
            model.textureInfo.put(name, new int[]{texWidth, texHeight, -1});
        }

        if (format > 9) {
            skipSoundFiles(r, format);
            int soundTableCount = r.readVarInt();
            for (int i = 0; i < soundTableCount; ++i) {
                r.readString();
                r.readString();
            }
        }

        int extraTextureCount = r.readVarInt();
        for (int i = 0; i < extraTextureCount; ++i) {
            String name = r.readString();
            byte[] texData = r.readByteArray();
            int texWidth = r.readVarInt();
            int texHeight = r.readVarInt();
            model.textures.put(name, texData);
            model.textureInfo.put(name, new int[]{texWidth, texHeight, -1});
        }

        int modelTableSize = r.readVarInt();
        for (int i = 0; i < modelTableSize; ++i) {
            r.readVarInt();
            r.readString();
        }

        int animationTableSize = r.readVarInt();
        for (int i = 0; i < animationTableSize; ++i) {
            r.readVarInt();
            r.readString();
        }

        int textureTableSize = r.readVarInt();
        for (int i = 0; i < textureTableSize; ++i) {
            r.readString();
            r.readString();
            int subTextureSize = r.readVarInt();
            for (int j = 0; j < subTextureSize; ++j) {
                r.readVarInt();
                r.readString();
            }
        }

        readProperties(r, model, format);
        copyRuntimeAnimations(model);
        return model;
    }

    private static BinaryModel readModern(Reader r, int format) {
        BinaryModel model = new BinaryModel();

        skipSoundFiles(r, format);
        skipFunctionFiles(r);
        skipLanguageFiles(r);

        if (format < 26) {
            int subEntityTotalCount = r.readVarInt();
            for (int i = 0; i < subEntityTotalCount; ++i) {
                skipSubEntity(r, format);
            }
            r.readVarInt();
        } else {
            int vehiclesTotalCount = r.readVarInt();
            for (int i = 0; i < vehiclesTotalCount; ++i) {
                skipSubEntity(r, format);
            }
            int projectilesTotalCount = r.readVarInt();
            for (int i = 0; i < projectilesTotalCount; ++i) {
                skipSubEntity(r, format);
            }
        }

        int unknownEntityFlag = r.readVarInt();
        if (unknownEntityFlag != 1) {
            throw new IllegalStateException("Expected 1 after SubEntities");
        }

        int animationCount = r.readVarInt();
        if (animationCount < 0 || animationCount > 1_000_000) {
            throw new IllegalStateException("unreasonable animation count: " + animationCount);
        }
        for (int i = 0; i < animationCount; ++i) {
            r.readVarInt();
            r.readString();
            readAnimations(r, format, model.allAnimations);
        }

        readAnimationControllers(r, format, true, model.animationControllers, model.controllers);

        int textureCount = r.readVarInt();
        if (textureCount < 0 || textureCount > 1_000_000) {
            throw new IllegalStateException("unreasonable texture count: " + textureCount);
        }
        for (int i = 0; i < textureCount; i++) {
            String name = r.readString();
            r.readString();
            byte[] texData = r.readByteArray();
            int texWidth = r.readVarInt();
            int texHeight = r.readVarInt();
            int imageFormat = r.readVarInt();
            r.readVarInt();
            int subTextureSize = r.readVarInt();
            for (int j = 0; j < subTextureSize; j++) {
                r.readVarInt();
                r.readString();
                r.readByteArray();
                r.readVarInt();
                r.readVarInt();
                r.readVarInt();
                r.readVarInt();
            }
            model.textures.put(name, texData);
            model.textureInfo.put(name, new int[]{texWidth, texHeight, imageFormat});
        }

        int modelTotalCount = r.readVarInt();
        if (modelTotalCount < 0 || modelTotalCount > 1_000_000) {
            throw new IllegalStateException("unreasonable model count: " + modelTotalCount);
        }
        for (int i = 0; i < modelTotalCount; ++i) {
            int modelType = r.readVarInt();
            r.readString();
            List<BinaryBone> bones = readGeometry(r);
            if (modelType == 1) {
                model.mainBones.addAll(bones);
            }
        }

        readProperties(r, model, format);
        copyRuntimeAnimations(model);
        return model;
    }

    private static List<BinaryBone> readGeometry(Reader r) {
        int boneCount = r.readVarInt();
        // The count is read from untrusted package data: reject absurd values and
        // never preallocate from it directly (a corrupt huge count would allocate
        // a massive backing array). The loop below still terminates as soon as the
        // reader runs out of bytes.
        if (boneCount < 0 || boneCount > 1_000_000) {
            throw new IllegalStateException("unreasonable bone count: " + boneCount);
        }
        List<BinaryBone> bones = new ArrayList<>(boneCount > 0 ? Math.min(boneCount, 256) : 16);
        for (int i = 0; i < boneCount; i++) {
            BinaryBone bone = new BinaryBone();
            bone.parentName = r.readString();
            int cubeCount = r.readVarInt();
            if (cubeCount < 0 || cubeCount > 1_000_000) {
                throw new IllegalStateException("unreasonable cube count: " + cubeCount);
            }
            for (int j = 0; j < cubeCount; j++) {
                int faceCount = r.readVarInt();
                if (faceCount < 0 || faceCount > 1_000_000) {
                    throw new IllegalStateException("unreasonable face count: " + faceCount);
                }
                for (int k = 0; k < faceCount; k++) {
                    BinaryFace face = new BinaryFace();
                    face.nx = r.readFloat();
                    face.ny = r.readFloat();
                    face.nz = r.readFloat();
                    for (int v = 0; v < 4; v++) {
                        face.px[v] = r.readFloat();
                        face.py[v] = r.readFloat();
                        face.pz[v] = r.readFloat();
                        face.u[v] = r.readFloat();
                        face.v[v] = r.readFloat();
                    }
                    bone.faces.add(face);
                }
                r.readVarInt();
                r.readVarInt();
                r.readVarInt();
            }
            bone.name = r.readString();
            r.readVarInt();
            r.readVarInt();
            r.readVarInt();
            r.readVarInt();
            r.readVarInt();
            bone.pivotX = r.readFloat();
            bone.pivotY = r.readFloat();
            bone.pivotZ = r.readFloat();
            bone.rotX = r.readFloat();
            bone.rotY = r.readFloat();
            bone.rotZ = r.readFloat();
            bones.add(bone);
        }

        r.readString();
        r.readFloat();
        r.readFloat();
        r.readFloat();
        r.readFloat();
        int visibleBoundsOffsetSize = r.readVarInt();
        for (int i = 0; i < visibleBoundsOffsetSize; i++) {
            r.readFloat();
        }
        r.readFloat();
        r.readFloat();
        int hasInfoJsonFlag = r.readVarInt();
        if (hasInfoJsonFlag > 0) {
            skipLegacyYsmInfo(r);
        }
        r.readVarInt();
        r.readVarInt();
        r.readVarInt();
        return bones;
    }

    private static void readProperties(Reader r, BinaryModel model, int format) {
        r.readString();
        int isNewVersionYsm = r.readVarInt();

        if (isNewVersionYsm != 0) {
            if (format <= 15) {
                r.readVarInt();
            }
            r.readString();
            r.readString();
            r.readString();
            r.readString();
            int authorsCount = r.readVarInt();
            for (int i = 0; i < authorsCount; i++) {
                r.readString();
                r.readString();
                int contactsCount = r.readVarInt();
                for (int j = 0; j < contactsCount; j++) {
                    r.readString();
                    r.readString();
                }
                r.readString();
            }
            int linksCount = r.readVarInt();
            for (int i = 0; i < linksCount; i++) {
                r.readString();
                r.readString();
            }
        }

        if (isNewVersionYsm == 0 && format <= 15) {
            // Legacy pre-V16 packages without the new ysm.json end the data
            // stream right after the metadata block (see YSMBinaryDeserializer#
            // parseYsmJson). Reading further would overrun the buffer and fail
            // the whole model load.
            return;
        }

        model.widthScale = r.readFloat();
        model.heightScale = r.readFloat();

        int extraAnimationsCount = r.readVarInt();
        for (int i = 0; i < extraAnimationsCount; i++) {
            model.extraAnimations.put(r.readString(), r.readString());
        }

        if (format > 9) {
            int extraAnimationButtonsCount = r.readVarInt();
            for (int i = 0; i < extraAnimationButtonsCount; i++) {
                r.readString();
                r.readString();
                r.readVarInt();
                int configurationFormsCount = r.readVarInt();
                for (int j = 0; j < configurationFormsCount; j++) {
                    r.readString();
                    r.readString();
                    r.readString();
                    r.readString();
                    r.readFloat();
                    r.readFloat();
                    r.readFloat();
                    int labelsSize = r.readVarInt();
                    for (int l = 0; l < labelsSize; l++) {
                        r.readString();
                        r.readString();
                    }
                }
            }
            int extraAnimationClassifyCount = r.readVarInt();
            for (int i = 0; i < extraAnimationClassifyCount; i++) {
                r.readString();
                int classificationExtrasCount = r.readVarInt();
                for (int j = 0; j < classificationExtrasCount; j++) {
                    String animationKey = r.readString();
                    String animationName = r.readString();
                    // Classified entries are the actual wheel animations shown
                    // after entering a submenu such as "#快捷交流". They must be
                    // part of extraAnimations, otherwise those submenu actions
                    // are never converted / playable in battle mode.
                    model.extraAnimations.putIfAbsent(animationKey, animationName);
                }
            }
        }

        model.defaultTexture = r.readString();
        r.readString();
        r.readVarInt();

        if (format > 4) {
            r.readVarInt();
        }
        if (format >= 15) {
            r.readVarInt();
            r.readVarInt();
        }
        if (format > 15) {
            r.readVarInt();
            if (format >= 32) {
                r.readVarInt();
            }
            r.readString();
            r.readString();
            int avatarsCount = r.readVarInt();
            for (int i = 0; i < avatarsCount; i++) {
                r.readString();
                r.readByteArray();
                r.readVarInt();
                r.readVarInt();
                r.readVarInt();
                r.readVarInt();
            }
        }

        if (format <= 15) {
            return;
        }

        int backgroundImagesCount = r.readVarInt();
        for (int i = 0; i < backgroundImagesCount; i++) {
            r.readString();
            r.readByteArray();
            r.readVarInt();
            r.readVarInt();
            r.readVarInt();
            r.readVarInt();
        }
    }

    private static void skipLegacyYsmInfo(Reader r) {
        r.readString();
        r.readString();
        int extraAnimationsCount = r.readVarInt();
        for (int i = 0; i < extraAnimationsCount; i++) {
            r.readString();
        }
        int authorsCount = r.readVarInt();
        for (int i = 0; i < authorsCount; i++) {
            r.readString();
        }
        r.readString();
        r.readVarInt();
    }

    private static void skipSubEntity(Reader r, int format) {
        if (format <= 26) {
            r.readString();
        }
        int animationCount = r.readVarInt();
        for (int i = 0; i < animationCount; ++i) {
            r.readString();
            skipAnimations(r, format);
        }
        // Sub-entity animation controllers: the count varint is followed by the
        // controllers themselves (see YSMBinaryDeserializer#parseAnimationControllers
        // with readName=false - for format > 15 only ONE hash string per controller,
        // unlike the main entity's name+hash pair). Treating the count as a
        // separator and requiring it to be 0 made every sub-entity with animation
        // controllers fail to load.
        skipAnimationControllers(r, format, false);
        r.readString();
        r.readByteArray();
        r.readVarInt();
        r.readVarInt();
        r.readVarInt();
        r.readVarInt();
        int subTextureSize = r.readVarInt();
        for (int i = 0; i < subTextureSize; ++i) {
            r.readVarInt();
            r.readString();
            r.readByteArray();
            r.readVarInt();
            r.readVarInt();
            r.readVarInt();
            r.readVarInt();
        }
        r.readString();
        skipGeometry(r);
        if (format > 26) {
            // matchIds: count + N strings (YSMBinaryDeserializer#parseSubEntity);
            // reading only one string misaligned every sub-entity with more than
            // one match id.
            int matchIdSize = r.readVarInt();
            for (int j = 0; j < matchIdSize; j++) {
                r.readString();
            }
        }
    }

    private static void skipGeometry(Reader r) {
        int boneCount = r.readVarInt();
        for (int i = 0; i < boneCount; i++) {
            r.readString();
            int cubeCount = r.readVarInt();
            for (int j = 0; j < cubeCount; j++) {
                int faceCount = r.readVarInt();
                for (int k = 0; k < faceCount; k++) {
                    r.skipBytes(12 + 4 * 20);
                }
                r.readVarInt();
                r.readVarInt();
                r.readVarInt();
            }
            r.readString();
            r.readVarInt();
            r.readVarInt();
            r.readVarInt();
            r.readVarInt();
            r.readVarInt();
            r.skipBytes(24);
        }
        r.readString();
        r.skipBytes(16);
        int visibleBoundsOffsetSize = r.readVarInt();
        r.skipBytes(4 * visibleBoundsOffsetSize);
        r.skipBytes(8);
        int hasInfoJsonFlag = r.readVarInt();
        if (hasInfoJsonFlag > 0) {
            skipLegacyYsmInfo(r);
        }
        r.readVarInt();
        r.readVarInt();
        r.readVarInt();
    }

    /**
     * Upper bound for any count in the modern animation section (animations, bones,
     * keyframes, timeline events, controller states, transitions, sounds).
     *
     * <p>Deliberately lower than the 1,000,000 used by the geometry sections: these
     * counts allocate one object (or a few) per item, so a legitimately large model is
     * still far below 100,000 items of one kind (a 20 fps animation channel with
     * 100,000 keyframes would be 83 minutes long), while 1,000,000 keyframes is roughly
     * 130 MB of heap from a payload that compresses to a few kilobytes - a decompression
     * bomb's payload, not a model.
     */
    private static final int MAX_ANIMATION_SECTION_COUNT = 100_000;

    /**
     * Read one count of the modern animation section and refuse an implausible value
     * before it drives a loop or an allocation. Centralised so a section added later
     * cannot silently reintroduce the unbounded-count defect (the timeline event array
     * had exactly that hole; see the note in {@code readAnimations}).
     */
    private static int readCount(Reader r, String what) {
        int count = r.readVarInt();
        if (count < 0 || count > MAX_ANIMATION_SECTION_COUNT) {
            throw new IllegalStateException("unreasonable " + what + ": " + count);
        }
        return count;
    }

    private static void skipAnimations(Reader r, int format) {
        int animationCount = readCount(r, "animation count");
        for (int animIndex = 0; animIndex < animationCount; ++animIndex) {
            r.readString();
            r.readFloat();
            r.readVarInt();
            if (format > 9) {
                r.readVarInt();
                r.readVarInt();
                int blendWeightMolangCount = readCount(r, "blend weight molang count");
                for (int i = 0; i < blendWeightMolangCount; i++) {
                    byte datatype = r.readByte();
                    if (datatype == 0x01) {
                        r.readFloat();
                    } else if (datatype == 0x02) {
                        r.readString();
                    }
                }
                r.readVarInt();
            }
            int boneCount = readCount(r, "bone count");
            for (int i = 0; i < boneCount; ++i) {
                r.readString();
                skipChannel(r);
                skipChannel(r);
                skipChannel(r);
            }
            int timelineEventGroupsCount = readCount(r, "timeline event group count");
            for (int i = 0; i < timelineEventGroupsCount; ++i) {
                int timelineEventsCount = readCount(r, "timeline event count");
                for (int j = 0; j < timelineEventsCount; ++j) {
                    r.readString();
                }
                r.readFloat();
            }
            if (format > 9) {
                int soundEffectsCount = readCount(r, "sound effect count");
                for (int i = 0; i < soundEffectsCount; i++) {
                    r.readString();
                    r.readFloat();
                }
            }
        }
    }

    /**
     * Parses the binary animation section (modern format, see YSMParserV3's
     * ParseAnimations) instead of skipping it, collecting the animations the
     * Epic Fight compat runtime needs (parallel loops, locomotion states,
     * hold/use condition overlays).
     */
    private static void readAnimations(Reader r, int format, Map<String, com.ysmef.compat.ysm.script.ScriptAnim> out) {
        int animationCount = readCount(r, "animation count");
        for (int animIndex = 0; animIndex < animationCount; ++animIndex) {
            com.ysmef.compat.ysm.script.ScriptAnim anim = new com.ysmef.compat.ysm.script.ScriptAnim();
            anim.name = r.readString();
            // The binary format stores the length in ticks (see YSMBinarySerializer's
            // "writeFloat(anim.length * 20f) // 还原ticks"); the runtime evaluator works
            // in seconds (like the keyframe times below), so convert here.
            anim.length = r.readFloat() / 20.0f;
            int loopMode = r.readVarInt();
            anim.loop = switch (loopMode) {
                case 1 -> com.ysmef.compat.ysm.script.ScriptAnim.LOOP_REPEAT;
                case 3 -> com.ysmef.compat.ysm.script.ScriptAnim.LOOP_HOLD;
                default -> com.ysmef.compat.ysm.script.ScriptAnim.LOOP_ONCE;
            };
            if (format > 9) {
                r.readVarInt();
                r.readVarInt();
                int blendWeightMolangCount = readCount(r, "blend weight molang count");
                for (int i = 0; i < blendWeightMolangCount; i++) {
                    byte datatype = r.readByte();
                    if (datatype == 0x01) {
                        r.readFloat();
                    } else if (datatype == 0x02) {
                        r.readString();
                    }
                }
                r.readVarInt();
            }
            int boneCount = readCount(r, "bone count");
            for (int i = 0; i < boneCount; ++i) {
                String boneName = r.readString();
                com.ysmef.compat.ysm.script.ScriptAnim.BoneChannels channels =
                        new com.ysmef.compat.ysm.script.ScriptAnim.BoneChannels();
                channels.rotation = readScriptChannel(r);
                channels.position = readScriptChannel(r);
                channels.scale = readScriptChannel(r);
                if (!channels.isEmpty()) {
                    anim.bones.put(boneName, channels);
                }
            }
            int timelineEventGroupsCount = readCount(r, "timeline event group count");
            for (int i = 0; i < timelineEventGroupsCount; ++i) {
                // The count comes from untrusted package data and the array below is
                // allocated from it before the first event has a chance to fail on a short
                // buffer, so it is validated like every count of this section: a crafted
                // package has to be a parse failure, not a heap request.
                int timelineEventsCount = readCount(r, "timeline event count");
                String[] code = new String[timelineEventsCount];
                for (int j = 0; j < timelineEventsCount; ++j) {
                    code[j] = r.readString();
                }
                float time = r.readFloat() / 20.0f;
                if (timelineEventsCount > 0) {
                    anim.timelines.add(new com.ysmef.compat.ysm.script.ScriptAnim.Timeline(time, code));
                }
            }
            if (format > 9) {
                int soundEffectsCount = readCount(r, "sound effect count");
                for (int i = 0; i < soundEffectsCount; i++) {
                    r.readString();
                    r.readFloat();
                }
            }
            out.put(anim.name, anim);
        }
    }

    /** Copy the runtime-relevant subset of allAnimations into the runtime map. */
    private static void copyRuntimeAnimations(BinaryModel model) {
        model.animations.clear();
        for (Map.Entry<String, com.ysmef.compat.ysm.script.ScriptAnim> entry : model.allAnimations.entrySet()) {
            if (com.ysmef.compat.ysm.script.ScriptJson.isRuntimeRelevant(entry.getKey())) {
                model.animations.put(entry.getKey(), entry.getValue());
            }
        }
    }

    private static com.ysmef.compat.ysm.script.ScriptAnim.Channel readScriptChannel(Reader r) {
        // One Key + Value per entry: validated before the first object is created,
        // because a channel declared with a million keyframes is a heap request.
        int keyframeCount = readCount(r, "keyframe count");
        if (keyframeCount == 0) {
            return null;
        }
        com.ysmef.compat.ysm.script.ScriptAnim.Channel channel = new com.ysmef.compat.ysm.script.ScriptAnim.Channel();
        for (int i = 0; i < keyframeCount; i++) {
            com.ysmef.compat.ysm.script.ScriptAnim.Key key = new com.ysmef.compat.ysm.script.ScriptAnim.Key();
            key.time = r.readFloat() / 20.0f;
            key.lerp = r.readVarInt();
            // Disk order is (firstTriple, hasPreData, [secondTriple]) - the
            // serializer writes preData FIRST when the keyframe has one (see
            // YSMBinarySerializer#writeChannel: pre, flag=1, post) and the
            // reference deserializer assigns firstData -> preData / secondData ->
            // postData (YSMBinaryDeserializer#parseChannel). Swapping them made
            // every keyframe with pre data evaluate with inverted pre/post
            // semantics (silent animation corruption on binary packages).
            com.ysmef.compat.ysm.script.ScriptAnim.Value first = readScriptValue(r);
            boolean hasPreData = r.readVarInt() > 0;
            if (hasPreData) {
                key.pre = first;
                key.post = readScriptValue(r);
            } else {
                key.post = first;
            }
            if (key.post != null) {
                channel.keys.add(key);
            }
        }
        return channel.keys.isEmpty() ? null : channel;
    }

    private static com.ysmef.compat.ysm.script.ScriptAnim.Value readScriptValue(Reader r) {
        com.ysmef.compat.ysm.script.ScriptAnim.Value value = new com.ysmef.compat.ysm.script.ScriptAnim.Value();
        for (int j = 0; j < 3; j++) {
            byte datatype = r.readByte();
            if (datatype == 0x01) {
                value.num[j] = r.readFloat();
            } else if (datatype == 0x02) {
                value.expr[j] = r.readString();
            }
        }
        return value;
    }

    private static void skipChannel(Reader r) {
        int keyframeCount = readCount(r, "keyframe count");
        for (int i = 0; i < keyframeCount; i++) {
            r.readFloat();
            r.readVarInt();
            for (int j = 0; j < 3; j++) {
                byte datatype = r.readByte();
                if (datatype == 0x01) {
                    r.readFloat();
                } else if (datatype == 0x02) {
                    r.readString();
                }
            }
            boolean hasPreData = r.readVarInt() > 0;
            if (hasPreData) {
                for (int j = 0; j < 3; j++) {
                    byte datatype = r.readByte();
                    if (datatype == 0x01) {
                        r.readFloat();
                    } else if (datatype == 0x02) {
                        r.readString();
                    }
                }
            }
        }
    }

    /** Parse a controller section whose contents are of no interest (sub-entities). */
    private static void skipAnimationControllers(Reader r, int format, boolean readName) {
        readAnimationControllers(r, format, readName, new LinkedHashMap<>(), null);
    }

    /**
     * Parses the animation-controller section, recording which animations each
     * controller's states play. The read order is byte-for-byte the one the previous
     * skipping version used (see YSMBinarySerializer#writeAnimationControllers), so this
     * cannot desynchronize the stream: only the discarding changed.
     *
     * <p>The state's {@code animations} entries are {@code (animationName, molangCondition)}
     * pairs, so the key is the animation. {@code on_entry}/{@code on_exit} are molang
     * scripts, not animation names, and are still discarded.
     *
     * @param out controller name -&gt; the animations its states play; for the legacy
     *            formats, which carry only a numeric controller id, the id becomes the key
     * @param machines receives every controller entry as a state machine, or null to drop them
     */
    private static void readAnimationControllers(Reader r, int format, boolean readName,
                                                 Map<String, List<String>> out,
                                                 List<com.ysmef.compat.ysm.script.ScriptController> machines) {
        int controllerCount = readCount(r, "animation controller count");
        for (int i = 0; i < controllerCount; i++) {
            String controllerName;
            if (format <= 15) {
                controllerName = "legacy#" + r.readVarInt();
            } else {
                // The main entity's controllers carry a name + hash pair, the
                // sub-entity ones only the hash (see the serializer's
                // writeAnimationControllers with writeName=false).
                controllerName = readName ? r.readString() : "";
                r.readString();
            }
            int animationCount = readCount(r, "controller animation count");
            for (int animIndex = 0; animIndex < animationCount; ++animIndex) {
                // (animationName, initialState) of this controller entry.
                String entryName = r.readString();
                com.ysmef.compat.ysm.script.ScriptController machine =
                        new com.ysmef.compat.ysm.script.ScriptController(entryName, r.readString());
                if (machines != null) {
                    machines.add(machine);
                }
                int statesCount = readCount(r, "controller state count");
                for (int s = 0; s < statesCount; s++) {
                    com.ysmef.compat.ysm.script.ScriptController.State state =
                            new com.ysmef.compat.ysm.script.ScriptController.State();
                    machine.states.put(r.readString(), state);
                    int animationsSize = readCount(r, "state animation count");
                    for (int j = 0; j < animationsSize; j++) {
                        String animation = r.readString();
                        String condition = r.readString();
                        state.animations.add(new com.ysmef.compat.ysm.script.ScriptController.Played(
                                animation == null ? "" : animation, condition == null ? "" : condition));
                        if (animation != null && !animation.isEmpty()) {
                            List<String> list = out.computeIfAbsent(
                                    controllerName.isEmpty() ? entryName : controllerName,
                                    key -> new ArrayList<>());
                            if (!list.contains(animation)) {
                                list.add(animation);
                            }
                        }
                    }
                    int transitionsSize = readCount(r, "state transition count");
                    for (int j = 0; j < transitionsSize; j++) {
                        String target = r.readString();
                        String condition = r.readString();
                        state.transitions.add(new com.ysmef.compat.ysm.script.ScriptController.Transition(
                                target == null ? "" : target, condition == null ? "" : condition));
                    }
                    int onEntryCount = readCount(r, "state on-entry script count");
                    for (int j = 0; j < onEntryCount; j++) {
                        state.scripts.add(r.readString());
                    }
                    int onExitCount = readCount(r, "state on-exit script count");
                    for (int j = 0; j < onExitCount; j++) {
                        state.scripts.add(r.readString());
                    }
                    if (r.readVarInt() != 0) {
                        r.readFloat();
                    } else {
                        int blendTransitionsCount = readCount(r, "state blend transition count");
                        for (int j = 0; j < blendTransitionsCount; j++) {
                            r.readFloat();
                            r.readFloat();
                        }
                    }
                    r.readVarInt();
                    if (format > 26) {
                        int soundEffectsCount = readCount(r, "sound effect count");
                        for (int j = 0; j < soundEffectsCount; j++) {
                            r.readString();
                        }
                    }
                }
            }
        }
    }

    private static void skipSoundFiles(Reader r, int format) {
        int soundCount = r.readVarInt();
        for (int i = 0; i < soundCount; i++) {
            r.readString();
            if (format > 15) {
                r.readString();
            }
            r.readByteArray();
        }
    }

    private static void skipFunctionFiles(Reader r) {
        int functionCount = r.readVarInt();
        for (int i = 0; i < functionCount; i++) {
            r.readString();
            r.readString();
            r.readByteArray();
        }
    }

    private static void skipLanguageFiles(Reader r) {
        int languageCount = r.readVarInt();
        for (int i = 0; i < languageCount; i++) {
            r.readString();
            r.readString();
            int nodesCount = r.readVarInt();
            for (int j = 0; j < nodesCount; j++) {
                r.readString();
                r.readString();
            }
        }
    }

    private static class Reader {
        private final ByteBuffer buf;

        Reader(byte[] data) {
            this.buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        }

        long readDword() {
            return buf.getInt() & 0xFFFFFFFFL;
        }

        float readFloat() {
            return buf.getFloat();
        }

        byte readByte() {
            return buf.get();
        }

        void skipBytes(int n) {
            if (n < 0 || n > buf.remaining()) {
                throw new IllegalStateException("Invalid skip length " + n + ", remaining " + buf.remaining());
            }
            buf.position(buf.position() + n);
        }

        int readVarInt() {
            int value = 0;
            int position = 0;
            while (true) {
                if (!buf.hasRemaining()) {
                    throw new IllegalStateException("VarInt exceeds remaining data");
                }
                byte currentByte = buf.get();
                value |= (currentByte & 0x7F) << position;
                if ((currentByte & 0x80) == 0) break;
                position += 7;
                if (position >= 35) throw new IllegalStateException("VarInt too big");
            }
            return value;
        }

        String readString() {
            int len = readVarInt();
            if (len == 0) return "";
            if (len < 0 || len > buf.remaining()) {
                throw new IllegalStateException("Invalid string length " + len + ", remaining " + buf.remaining());
            }
            byte[] bytes = new byte[len];
            buf.get(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }

        byte[] readByteArray() {
            int len = readVarInt();
            if (len == 0) return new byte[0];
            if (len < 0 || len > buf.remaining()) {
                throw new IllegalStateException("Invalid byte array length " + len + ", remaining " + buf.remaining());
            }
            byte[] bytes = new byte[len];
            buf.get(bytes);
            return bytes;
        }
    }
}
