package com.pockide.environment;

import java.io.File;

/** Conservative project detector. It identifies layouts; it does not claim unsupported build formats work. */
final class PcProjectDetector {
    private PcProjectDetector() {}

    static PcProjectType detect(File root) {
        if (root == null || !root.isDirectory()) return PcProjectType.UNKNOWN;
        if (new File(root, "project_config").isFile() ||
            new File(root, "data/project_config").isFile() ||
            (new File(root, "data/java").exists() && new File(root, "data/logic").exists())) {
            return PcProjectType.SKETCHWARE;
        }
        if (new File(root, "project.properties").isFile() ||
            (new File(root, "src").isDirectory() && new File(root, "AndroidManifest.xml").isFile() &&
             !new File(root, "build.gradle").isFile() && !new File(root, "app/build.gradle").isFile())) {
            return PcProjectType.AIDE_LEGACY;
        }
        if (new File(root, "app/build.gradle").isFile() || new File(root, "app/build.gradle.kts").isFile() ||
            new File(root, "build.gradle").isFile() || new File(root, "build.gradle.kts").isFile()) {
            if (new File(root, ".classpath").isFile() || new File(root, "project.properties").isFile())
                return PcProjectType.AIDE_GRADLE;
            return PcProjectType.ANDROID_STUDIO;
        }
        return PcProjectType.UNKNOWN;
    }

    static String label(PcProjectType type) {
        switch (type) {
            case ANDROID_STUDIO: return "Android Studio";
            case AIDE_GRADLE: return "AIDE · Gradle";
            case AIDE_LEGACY: return "AIDE · Legacy";
            case SKETCHWARE: return "Sketchware / SWB";
            case AUTO: return "Auto Detect";
            default: return "Unknown project";
        }
    }

    static boolean usesCurrentGradleEngine(PcProjectType type) {
        return type == PcProjectType.ANDROID_STUDIO || type == PcProjectType.AIDE_GRADLE;
    }

    static String limitation(PcProjectType type) {
        switch (type) {
            case SKETCHWARE:
                return "Sketchware structure detected. SWB extraction and Sketchware logic/resource conversion are not implemented yet. This project will not be sent to the Gradle builder.";
            case AIDE_LEGACY:
                return "Legacy AIDE project detected. Its project.properties / Ant-style build format needs a dedicated AIDE importer and build adapter.";
            default:
                return "Project structure was not recognized. Choose the correct project type or open a supported Gradle project.";
        }
    }
}
