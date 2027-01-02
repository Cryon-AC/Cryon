package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

/**
 * The code rules of the plugin's modules: a file of at most {@value #FILE_LINES} lines, a method of at most
 * {@value #METHOD_LINES}, and a class of a check family used by that family alone (what several need belongs outside the
 * families). {@code code-rules.tsv} lists what broke them when the test was written, each with the most lines it may
 * have: the list may shrink, never grow. {@link #TABLES} are exempt from the file rule: one short entry per item.
 *
 * <p>{@code ./gradlew :platform-spigot18:test --tests '*CodeRulesTest*' -Dcoderules.update=true} takes out of the list
 * what no longer needs it and lowers the rest; it never adds or raises an entry.
 */
class CodeRulesTest {

    private static final int FILE_LINES = 500;
    private static final int METHOD_LINES = 60;
    /** Limits are rounded up to this, so that two changes merged side by side do not break the test together. */
    private static final int STEP = 25;
    private static final Path LIST = Paths.get("src/test/resources/code-rules.tsv");
    private static final String[] SOURCES = {"geometry/src/main/java", "core/src/main/java", "replay/src/main/java",
        "platform-spigot18/src/main/java", "platform-spigot18/src/modern/java", "recorder/src/main/java"};
    private static final Set<String> TABLES = new HashSet<>(Arrays.asList("CheckType", "Protocols", "BlockShapes",
            "RayShapes", "TraceRecords", "ConnectionEvents", "ConnectionEventsTee", "ContextListeners",
            "PlayerContext"));
    /** The lists of every check a client gets, in {@code core/check}: they name each family. */
    private static final Set<String> CHECK_LISTS = new HashSet<>(Arrays.asList("CheckSet", "ModernCheckSet", "ModernGates",
            "RuleScope"));
    private static final Pattern FAMILY = Pattern.compile("com\\.rajozost\\.anticheat\\.core\\.check\\.([a-z0-9]+)\\..*");

    @Test
    void theRulesHoldButForTheListedExceptions() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        List<JavaFileObject> files = new ArrayList<>();
        for (String root : SOURCES) {
            try (Stream<Path> paths = Files.walk(Paths.get("..", root))) {
                for (Path p : paths.filter(f -> f.toString().endsWith(".java")).sorted().collect(Collectors.toList())) {
                    files.add(source(p.getFileName().toString(),
                            new String(Files.readAllBytes(p), StandardCharsets.UTF_8)));
                }
            }
        }
        assertTrue(files.size() > 500, "only " + files.size() + " files read");
        measure(files, found);
        Map<String, Integer> listed = listed();
        if (Boolean.getBoolean("coderules.update")) {
            write(found, listed);
            return;
        }
        List<String> broken = compare(found, listed);
        assertTrue(broken.isEmpty(), () -> String.join("\n", broken));
    }

    /** The test itself: each rule finds what breaks it, and nothing else. */
    @Test
    void eachRuleFindsWhatBreaksIt() throws IOException {
        String body = new String(new char[METHOD_LINES]).replace("\0", "        ;\n");
        String code = "package com.rajozost.anticheat.core.check.aim;\n"
                + "import com.rajozost.anticheat.core.check.SubCheck;\n"
                + "import com.rajozost.anticheat.core.check.aim.Turn;\n"
                + "import com.rajozost.anticheat.core.check.wall.BlockView;\n"
                + "class Example {\n    void brief() {\n    }\n    void tooLong() {\n" + body + "    }\n}\n"
                + new String(new char[FILE_LINES]).replace('\0', '\n');
        Map<String, Integer> found = new TreeMap<>();
        measure(new ArrayList<>(Arrays.asList(source("Example.java", code))), found);
        Map<String, Integer> expected = new TreeMap<>();
        expected.put("file\tcore.check.aim.Example", code.split("\n", -1).length - 1);
        expected.put("method\tcore.check.aim.Example.tooLong", METHOD_LINES + 2);
        expected.put("import\tcore.check.aim.Example uses core.check.wall.BlockView", 0);
        assertEquals(expected, found);
        assertEquals(3, compare(found, new TreeMap<>()).size());
        assertEquals(new ArrayList<>(), compare(found, rounded(found)));
        assertEquals(3, compare(new TreeMap<>(), rounded(found)).size(), "entries nothing needs");
    }

    /** Adds what breaks a rule to {@code found}: its key in the list, and its lines (0 for an import). */
    private static void measure(List<JavaFileObject> files, Map<String, Integer> found) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        JavacTask task = (JavacTask) compiler.getTask(null, null, null, Arrays.asList("-proc:none"), null, files);
        SourcePositions at = Trees.instance(task).getSourcePositions();
        for (CompilationUnitTree unit : task.parse()) {
            String name = new File(unit.getSourceFile().getName()).getName().replace(".java", "");
            String full = unit.getPackageName() + "." + name;
            String text = unit.getSourceFile().getCharContent(true).toString();
            int lines = (int) text.chars().filter(c -> c == '\n').count();
            if (lines > FILE_LINES && !TABLES.contains(name)) {
                found.put("file\t" + brief(full), lines);
            }
            for (ImportTree i : unit.getImports()) {
                String used = i.getQualifiedIdentifier().toString();
                Matcher family = FAMILY.matcher(used);
                if (family.matches() && !CHECK_LISTS.contains(name) && !full.contains(".core.check." + family.group(1) + ".")
                        && full.startsWith("com.rajozost.anticheat.core.")) {
                    found.put("import\t" + brief(full) + " uses " + brief(used), 0);
                }
            }
            new Methods(unit, at, brief(unit.getPackageName() + "."), found).scan(unit, null);
        }
    }

    /** The methods of a file longer than {@link #METHOD_LINES}; of overloads, the longest. */
    private static final class Methods extends TreeScanner<Void, Void> {
        private final CompilationUnitTree unit;
        private final SourcePositions at;
        private final Map<String, Integer> found;
        private String owner;

        Methods(CompilationUnitTree unit, SourcePositions at, String owner, Map<String, Integer> found) {
            this.unit = unit;
            this.at = at;
            this.owner = owner;
            this.found = found;
        }

        @Override
        public Void visitClass(ClassTree type, Void none) {
            String outer = owner;
            owner = outer + (type.getSimpleName().length() == 0 ? "(anonymous)" : type.getSimpleName()) + ".";
            super.visitClass(type, none);
            owner = outer;
            return null;
        }

        @Override
        public Void visitMethod(MethodTree method, Void none) {
            long end = at.getEndPosition(unit, method);
            if (method.getBody() != null && end >= 0) {
                int lines = (int) (unit.getLineMap().getLineNumber(end)
                        - unit.getLineMap().getLineNumber(at.getStartPosition(unit, method)) + 1);
                if (lines > METHOD_LINES) {
                    found.merge("method\t" + owner + method.getName(), lines, Math::max);
                }
            }
            return super.visitMethod(method, none);
        }
    }

    private static List<String> compare(Map<String, Integer> found, Map<String, Integer> listed) {
        List<String> broken = new ArrayList<>();
        found.forEach((key, lines) -> {
            Integer most = listed.get(key);
            if (most == null || lines > most) {
                broken.add(key.replace('\t', ' ') + (lines == 0 ? ": move what both need out of the check family"
                        : ": " + lines + " lines, at most " + (most != null ? most
                                : key.startsWith("file") ? FILE_LINES : METHOD_LINES) + ": split it"));
            }
        });
        for (String key : listed.keySet()) {
            if (!found.containsKey(key)) {
                broken.add(key.replace('\t', ' ') + ": needs no exception any more, take it out of " + LIST
                        + " (-Dcoderules.update=true)");
            }
        }
        return broken;
    }

    private static Map<String, Integer> rounded(Map<String, Integer> found) {
        Map<String, Integer> limits = new TreeMap<>();
        found.forEach((key, lines) -> limits.put(key, (lines + STEP - 1) / STEP * STEP));
        return limits;
    }

    private static Map<String, Integer> listed() throws IOException {
        Map<String, Integer> listed = new TreeMap<>();
        for (String line : Files.readAllLines(LIST, StandardCharsets.UTF_8)) {
            if (!line.isEmpty() && !line.startsWith("#")) {
                int tab = line.lastIndexOf('\t');
                listed.put(line.substring(0, tab), Integer.valueOf(line.substring(tab + 1)));
            }
        }
        return listed;
    }

    private static void write(Map<String, Integer> found, Map<String, Integer> listed) throws IOException {
        Map<String, Integer> limits = rounded(found);
        List<String> out = new ArrayList<>();
        for (String line : Files.readAllLines(LIST, StandardCharsets.UTF_8)) {
            if (line.startsWith("#")) {
                out.add(line);
            }
        }
        listed.forEach((key, most) -> {
            if (limits.containsKey(key)) {
                out.add(key + "\t" + Math.min(most, limits.get(key)));
            }
        });
        Files.write(LIST, out, StandardCharsets.UTF_8);
    }

    private static String brief(String name) {
        return name.replace("com.rajozost.anticheat.", "");
    }

    private static JavaFileObject source(String name, String text) {
        return new SimpleJavaFileObject(URI.create("string:///" + name), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return text;
            }
        };
    }
}
