package com.pockide.environment;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.List;

/**
 * Runs a native tool. Unlike a plain ProcessBuilder loop it returns the exit code
 * and merges stdout+stderr, so a failing tool can never look like a success.
 */
final class PcProc {
    public static final class Result {
        public final int exitCode;
        public final String output;
        Result(int c, String o) { exitCode = c; output = o; }
        public boolean ok() { return exitCode == 0; }
    }

    private PcProc() {}

    public static Result run(List<String> cmd, File workDir) throws PcException {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            if (workDir != null) pb.directory(workDir);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
            }
            int code = p.waitFor();
            return new Result(code, sb.toString());
        } catch (Exception e) {
            throw new PcException("Could not start: " + cmd.get(0) + " (" + e.getMessage() + ")", e);
        }
    }
}
