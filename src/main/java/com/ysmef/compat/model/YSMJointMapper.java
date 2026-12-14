package com.ysmef.compat.model;

import com.ysmef.compat.ysm.YSMGeoModel;

/** Retains the host API and selects its naming and alternate-form rules. */
public final class YSMJointMapper {
    private static final BipedMapping MAPPING = new BipedMapping(JointTable.PROFILE);
    static final int JOINT_CHEST = BipedJoints.CHEST;
    public static final int JOINT_TORSO = BipedJoints.TORSO;

    private YSMJointMapper() {}

    public static int resolveJointId(YSMGeoModel.Bone bone) {
        return MAPPING.resolveJointId(bone);
    }

    public static int resolveJointId(YSMGeoModel.Bone bone, YSMGeoModel model) {
        return MAPPING.resolveJointId(bone, model);
    }

    static float hipHeight(YSMGeoModel model) {
        return MAPPING.hipHeight(model);
    }

    static float geometryHeight(YSMGeoModel.Bone bone, YSMGeoModel model) {
        return MAPPING.geometryHeight(bone, model);
    }

    static float geometryLateral(YSMGeoModel.Bone bone, YSMGeoModel model) {
        return MAPPING.geometryLateral(bone, model);
    }

    static float geometryTop(YSMGeoModel.Bone bone, YSMGeoModel model) {
        return MAPPING.geometryTop(bone, model);
    }

    static float sideConvention(YSMGeoModel model) {
        return MAPPING.sideConvention(model);
    }

    static float thighLength(YSMGeoModel model) {
        return MAPPING.thighLength(model);
    }

    static float limbLateralUnit(YSMGeoModel model) {
        return MAPPING.limbLateralUnit(model);
    }

    static boolean isSidedLimbJoint(int joint) {
        return MAPPING.isSidedLimbJoint(joint);
    }

    static int mirroredJoint(int joint) {
        return BipedMapping.mirroredJoint(joint);
    }

    static YSMGeoModel.Bone mappedAncestor(YSMGeoModel.Bone bone) {
        return MAPPING.mappedAncestor(bone);
    }

    public static boolean isDirectlyMapped(YSMGeoModel.Bone bone) {
        return MAPPING.isDirectlyMapped(bone);
    }

    public static String normalize(String boneName) {
        return MAPPING.normalize(boneName);
    }

    public static String normalizeBoneName(String boneName) {
        return MAPPING.normalizeBoneName(boneName);
    }
}
