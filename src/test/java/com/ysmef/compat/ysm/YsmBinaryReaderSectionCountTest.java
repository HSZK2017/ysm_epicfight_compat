package com.ysmef.compat.ysm;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks the section-count guards of {@link YsmBinaryReader}.
 *
 * <p>Counts are read from package data the client may not control (a third-party
 * {@code .ysm}, or one the connected server sent), so each one has to be refused
 * <i>before</i> it drives a loop or an allocation. The per-timeline event count was the
 * first hole found: {@code String[] code = new String[timelineEventsCount]} allocated
 * straight from a varint read out of the stream, so a crafted package could ask for an
 * array of {@code Integer.MAX_VALUE} references (roughly 8-17 GB) from a payload a few
 * dozen bytes long. A later audit found the same defect in the rest of the modern
 * animation section (keyframes, bones, controller states/transitions - measured at
 * ~14.8x the payload as heap, a fatal OOM in a 48 MiB heap), which is why every count of
 * that section now goes through {@code readCount} and why this file pins more than the
 * original timeline case. {@link YsmModelPackage#load} catches {@code Exception} and
 * {@code StackOverflowError}, not {@code OutOfMemoryError}, so an allocation like that
 * escapes as a fatal error rather than a rejected model.
 *
 * <p>The payloads below are minimal well-formed modern-format prefixes; they are
 * deliberately not complete models and every test stops inside the section under test.
 * What is pinned is each guard: the reader refuses an absurd declared count <i>by
 * name</i>, and does not refuse a legitimate one.
 */
class YsmBinaryReaderSectionCountTest {

    /**
     * A modern-format (16) package prefix that reaches the timeline section of one
     * animation. Every field is written exactly as {@code Reader} reads it: little
     * endian dword and float, LEB128 varints, and a length-prefixed string.
     */
    private static byte[] modernPayload(int animationCount, int timelineEventsCount) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeDword(out, 16);                    // format -> readModern (format > 15)
        writeVarInt(out, 0);                    // soundCount
        writeVarInt(out, 0);                    // functionCount
        writeVarInt(out, 0);                    // languageCount
        writeVarInt(out, 0);                    // subEntityTotalCount (format < 26)
        writeVarInt(out, 0);                    // the bare varint read after the sub entities
        writeVarInt(out, 1);                    // unknownEntityFlag: must be 1
        writeVarInt(out, animationCount);       // <-- the pre-existing cap covers this one
        if (animationCount != 1) {
            // The guard rejects before the loop body reads anything, so the payload can
            // stop here for the hostile case.
            return out.toByteArray();
        }
        writeVarInt(out, 0);                    // per animation: leading varint
        writeString(out, "");                   // per animation: name
        // ---- readAnimations ----
        writeVarInt(out, 1);                    // animations in this blob
        writeString(out, "a");                  // animation name
        writeFloat(out, 20.0f);                 // length in ticks -> 1 s
        writeVarInt(out, 0);                    // loop mode
        writeVarInt(out, 0);                    // format > 9: bare varint
        writeVarInt(out, 0);                    // format > 9: bare varint
        writeVarInt(out, 0);                    // format > 9: blendWeightMolangCount
        writeVarInt(out, 0);                    // format > 9: trailing varint
        writeVarInt(out, 0);                    // boneCount: no channels
        writeVarInt(out, 1);                    // timelineEventGroupsCount
        writeVarInt(out, timelineEventsCount);  // <-- the value under test
        // Enough events for the legitimate case (2). The hostile case is rejected before
        // it reads them, so writing them unconditionally is harmless.
        writeString(out, "");
        writeString(out, "");
        writeFloat(out, 20.0f);                 // group time
        writeVarInt(out, 0);                    // soundEffectsCount (format > 9)
        return out.toByteArray();
    }

    @Test
    void aCraftedTimelineEventCountIsRefusedByName() {
        Throwable failure = readExpectingFailure(modernPayload(1, 1_000_001));
        assertTrue(isTimelineCountRejection(failure),
                "a declared event count of 1000001 must be refused by name - not turned into an array "
                        + "allocation and then reported as an unrelated parse error; got: " + failure);
    }

    @Test
    void aLegitimateTimelineEventCountIsNotRejected() {
        // The same payload with a count inside the cap. Whatever happens next is this
        // prefix being incomplete, which is expected - what must not happen is the
        // count guard firing on a model that declares two events.
        Throwable failure = readExpectingFailure(modernPayload(1, 2));
        assertFalse(isTimelineCountRejection(failure),
                "a legitimate event count must not be rejected; got: " + failure);
    }

    @Test
    void theNeighbouringAnimationCountGuardStillHolds() {
        // animationCount already had a cap before this change; pinning it keeps the new
        // guard from being read as a replacement for the old one.
        Throwable failure = readExpectingFailure(modernPayload(1_000_001, 1));
        assertTrue(failure instanceof IllegalStateException
                        && String.valueOf(failure.getMessage()).contains("unreasonable animation count"),
                "the pre-existing animation-count cap must keep working; got: " + failure);
    }

    /**
     * The audit found the same unbounded-count defect in the rest of the modern animation
     * section: a channel could declare a million keyframes and have the reader allocate a
     * {@code Key} + {@code Value} for each one (measured: ~14.8x the payload as heap, a
     * fatal OOM in a 48 MiB heap). The count is now refused before the first object.
     */
    @Test
    void aCraftedKeyframeCountIsRefusedByName() {
        Throwable failure = readExpectingFailure(modernPayloadWithKeyframes(100_001));

        assertTrue(isCountRejection(failure, "keyframe count"),
                "a channel declaring 100001 keyframes must be refused by name; got: " + failure);
    }

    @Test
    void aLegitimateKeyframeCountIsNotRejected() {
        Throwable failure = readExpectingFailure(modernPayloadWithKeyframes(1));

        assertFalse(isCountRejection(failure, "keyframe count"),
                "one keyframe per channel is legitimate; got: " + failure);
    }

    @Test
    void aCraftedBoneCountIsRefusedByName() {
        Throwable failure = readExpectingFailure(modernPayloadWithBoneCount(100_001));

        assertTrue(isCountRejection(failure, "bone count"),
                "an animation declaring 100001 bones must be refused by name; got: " + failure);
    }

    @Test
    void aCraftedControllerCountIsRefusedByName() {
        Throwable failure = readExpectingFailure(modernPayloadWithControllerCount(100_001));

        assertTrue(isCountRejection(failure, "animation controller count"),
                "an animation-controller section declaring 100001 controllers must be refused by name; got: "
                        + failure);
    }

    /** The failure of reading {@code payload}, or null when it parsed. */
    private static Throwable readExpectingFailure(byte[] payload) {
        try {
            YsmBinaryReader.read(payload);
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    private static boolean isTimelineCountRejection(Throwable failure) {
        return failure instanceof IllegalStateException
                && String.valueOf(failure.getMessage()).contains("timeline event count");
    }

    /** Whether the reader refused the count of the named kind (the guards all share the wording). */
    private static boolean isCountRejection(Throwable failure, String what) {
        return failure instanceof IllegalStateException
                && String.valueOf(failure.getMessage()).contains("unreasonable " + what);
    }

    /**
     * A modern-format prefix that reaches the animation section (see {@link #modernPayload}):
     * format 16, empty sound/function/language sections, no sub-entities, then the main
     * animation count.
     */
    private static void writeModernPrefix(ByteArrayOutputStream out) {
        writeDword(out, 16);                    // format -> readModern (format > 15)
        writeVarInt(out, 0);                    // soundCount
        writeVarInt(out, 0);                    // functionCount
        writeVarInt(out, 0);                    // languageCount
        writeVarInt(out, 0);                    // subEntityTotalCount (format < 26)
        writeVarInt(out, 0);                    // the bare varint read after the sub entities
        writeVarInt(out, 1);                    // unknownEntityFlag: must be 1
    }

    /** Prefix through the first animation's leading fields, ending at its bone count. */
    private static void writeModernAnimationStart(ByteArrayOutputStream out, int boneCount) {
        writeModernPrefix(out);
        writeVarInt(out, 1);                    // main animationCount (one model animation)
        writeVarInt(out, 0);                    // per animation: leading varint
        writeString(out, "anim");               // per animation: name
        writeVarInt(out, 1);                    // animations in this blob (readAnimations)
        writeString(out, "a");                  // animation name
        writeFloat(out, 20.0f);                 // length in ticks -> 1 s
        writeVarInt(out, 0);                    // loop mode
        writeVarInt(out, 0);                    // format > 9: bare varint
        writeVarInt(out, 0);                    // format > 9: bare varint
        writeVarInt(out, 0);                    // format > 9: blendWeightMolangCount
        writeVarInt(out, 0);                    // format > 9: trailing varint
        writeVarInt(out, boneCount);            // <-- per animation: bone count
    }

    private static byte[] modernPayloadWithBoneCount(int boneCount) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeModernAnimationStart(out, boneCount);
        return out.toByteArray();
    }

    /** The same prefix, ending at the first channel's keyframe count. */
    private static byte[] modernPayloadWithKeyframes(int keyframeCount) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeModernAnimationStart(out, 1);
        writeString(out, "bone");               // the one bone's name
        writeVarInt(out, keyframeCount);        // <-- rotation channel: keyframe count
        if (keyframeCount == 1) {
            // A minimal legitimate keyframe: time, lerp, three absent values, no pre-data.
            writeFloat(out, 0.0f);
            writeVarInt(out, 0);
            writeVarInt(out, 0);
            writeVarInt(out, 0);
            writeVarInt(out, 0);
            writeVarInt(out, 0);
            writeVarInt(out, 0);                // position channel: no keyframes
            writeVarInt(out, 0);                // scale channel: no keyframes
            writeVarInt(out, 0);                // timelineEventGroupsCount
            writeVarInt(out, 0);                // soundEffectsCount (format > 9)
        }
        return out.toByteArray();
    }

    /** The same prefix with a complete empty animation, ending at the controller count. */
    private static byte[] modernPayloadWithControllerCount(int controllerCount) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeModernAnimationStart(out, 0);
        writeVarInt(out, 0);                    // timelineEventGroupsCount
        writeVarInt(out, 0);                    // soundEffectsCount (format > 9)
        writeVarInt(out, controllerCount);      // <-- animation controller count
        return out.toByteArray();
    }

    private static void writeDword(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 24) & 0xFF);
    }

    private static void writeFloat(ByteArrayOutputStream out, float value) {
        writeDword(out, Float.floatToRawIntBits(value));
    }

    private static void writeVarInt(ByteArrayOutputStream out, int value) {
        int remaining = value;
        do {
            int b = remaining & 0x7F;
            remaining >>>= 7;
            if (remaining != 0) {
                b |= 0x80;
            }
            out.write(b);
        } while (remaining != 0);
    }

    private static void writeString(ByteArrayOutputStream out, String value) {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, utf8.length);
        out.write(utf8, 0, utf8.length);
    }
}
