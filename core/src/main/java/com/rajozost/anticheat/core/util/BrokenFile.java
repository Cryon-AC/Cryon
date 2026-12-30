package com.rajozost.anticheat.core.util;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** A data file that cannot be read is kept beside the new one instead of being written over. */
public final class BrokenFile {

    static final String SUFFIX = ".broken";

    private BrokenFile() {
    }

    /** Renames {@code file} and returns its new name. An earlier one set aside is replaced. */
    public static String setAside(File file) throws IOException {
        File kept = new File(file.getPath() + SUFFIX);
        Files.move(file.toPath(), kept.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return kept.getName();
    }

    /** What to tell the owner after {@code file} could not be read: where it is now. */
    public static String kept(File file) {
        try {
            return "kept as " + setAside(file);
        } catch (IOException e) {
            return "and it cannot be kept: " + e;
        }
    }
}
