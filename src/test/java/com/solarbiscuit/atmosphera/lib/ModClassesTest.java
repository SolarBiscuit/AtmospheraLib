package com.solarbiscuit.atmosphera.lib;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Rules read from the compiled classes (0.18.0). All six mods share this JVM and most test launches, so a mod that names
 * another mod's class works in both and fails only for a player who has one without the other. And a mesh hook runs on the
 * chunk builders' threads, where the client's own state is not to be read.
 */
class ModClassesTest {
    private static final String BASE = "com/solarbiscuit/atmosphera/";
    private static final String CLIENT = "net/minecraft/client/Minecraft";
    private static final Set<String> HOOKS = Set.of(BASE + "lib/mesh/BlockMeshHook", BASE + "lib/mesh/FluidMeshHook");
    private static final Map<String, List<byte[]>> CLASSES = new HashMap<>();

    @BeforeAll
    static void read() throws Exception {
        for (FamilyBoot.ModEntry mod : FamilyBoot.boot()) {
            Path root = Path.of(Class.forName(mod.className()).getProtectionDomain().getCodeSource().getLocation().toURI());
            List<byte[]> classes = new ArrayList<>();
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                    classes.add(Files.readAllBytes(file));
                }
            }
            CLASSES.put(mod.modId(), classes);
        }
    }

    private static String folder(String modId) {
        return BASE + (modId.equals("atmospheralib") ? "lib" : modId) + "/";
    }

    @Test
    void noModNamesAnotherModsClasses() {
        Set<String> wrong = new TreeSet<>();
        int read = 0;
        for (Map.Entry<String, List<byte[]>> mod : CLASSES.entrySet()) {
            for (byte[] bytes : mod.getValue()) {
                read++;
                // The constant pool holds every name a class links to, in plain text
                String text = new String(bytes, StandardCharsets.ISO_8859_1);
                for (String other : FamilyBoot.MOD_IDS) {
                    if (!other.equals(mod.getKey()) && !other.equals("atmospheralib") && text.contains(folder(other))) {
                        wrong.add(new ClassReader(bytes).getClassName() + " names " + folder(other));
                    }
                }
            }
        }
        assertTrue(read > 300, "only " + read + " classes read");
        assertTrue(wrong.isEmpty(), "fails with only one of the two mods installed: " + wrong);
    }

    @Test
    void meshHooksLeaveTheClientAlone() throws IOException {
        Set<String> wrong = new TreeSet<>();
        int hooks = 0;
        for (List<byte[]> mod : CLASSES.values()) {
            for (byte[] bytes : mod) {
                ClassNode node = new ClassNode();
                new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                Map<String, MethodNode> methods = new HashMap<>();
                node.methods.forEach(m -> methods.put(m.name + m.desc, m));
                Deque<String> todo = new ArrayDeque<>();
                if (node.interfaces.stream().anyMatch(HOOKS::contains)) {
                    node.methods.stream().filter(m -> !m.name.startsWith("<")).forEach(m -> todo.add(m.name + m.desc));
                }
                for (MethodNode method : node.methods) {
                    for (AbstractInsnNode insn : method.instructions) {
                        if (insn instanceof InvokeDynamicInsnNode lambda
                                && HOOKS.contains(Type.getReturnType(lambda.desc).getInternalName())) {
                            for (Object arg : lambda.bsmArgs) {
                                if (arg instanceof Handle handle && handle.getOwner().equals(node.name)) {
                                    todo.add(handle.getName() + handle.getDesc());
                                }
                            }
                        }
                    }
                }
                hooks += todo.isEmpty() ? 0 : 1;
                Set<String> seen = new HashSet<>();
                while (!todo.isEmpty()) {
                    MethodNode method = methods.get(todo.poll());
                    if (method == null || !seen.add(method.name + method.desc)) {
                        continue;
                    }
                    for (AbstractInsnNode insn : method.instructions) {
                        if (insn instanceof MethodInsnNode call) {
                            if (call.owner.equals(CLIENT)) {
                                wrong.add(node.name + "." + method.name);
                            } else if (call.owner.equals(node.name)) {
                                todo.add(call.name + call.desc);
                            }
                        }
                    }
                }
            }
        }
        assertTrue(hooks >= 5, "only " + hooks + " classes with mesh hooks found");
        assertTrue(wrong.isEmpty(), "a mesh hook asks the client on a builder thread: " + wrong);
    }

    /**
     * Mixin 0.8.5 shares one list of temporary slots between all hooks on a method and does not check that the second slot
     * of a double or long is free. A hook on a call with such arguments is safe only when it comes first: a mixin
     * priority below the default 1000, and before the class's other argument hooks (Gale 0.11.6 with Visus: VerifyError).
     */
    @Test
    void hooksOnWideArgumentsComeFirst() {
        Set<String> wrong = new TreeSet<>();
        int hooks = 0;
        for (List<byte[]> mod : CLASSES.values()) {
            for (byte[] bytes : mod) {
                ClassNode node = new ClassNode();
                new ClassReader(bytes).accept(node, ClassReader.SKIP_CODE);
                AnnotationNode mixin = annotation(node.invisibleAnnotations, "/Mixin;");
                if (mixin == null) {
                    continue;
                }
                Object priority = value(mixin, "priority");
                boolean narrowBefore = false;
                for (MethodNode method : node.methods) {
                    AnnotationNode hook = annotation(method.visibleAnnotations, "/ModifyArg;", "/ModifyArgs;", "/Redirect;");
                    if (hook == null || !(value(hook, "at") instanceof AnnotationNode at)
                            || !(value(at, "target") instanceof String target) || target.indexOf('(') < 0) {
                        continue;
                    }
                    boolean wide = false;
                    for (Type argument : Type.getArgumentTypes(target.substring(target.indexOf('(')))) {
                        wide |= argument.getSize() == 2;
                    }
                    hooks++;
                    if (wide && (narrowBefore || !(priority instanceof Integer p && p < 1000))) {
                        wrong.add(node.name + "." + method.name);
                    }
                    narrowBefore |= !wide;
                }
            }
        }
        assertTrue(hooks >= 8, "only " + hooks + " argument hooks found");
        assertTrue(wrong.isEmpty(), "can overwrite another mod's local variable: " + wrong);
    }

    private static AnnotationNode annotation(List<AnnotationNode> list, String... ends) {
        if (list != null) {
            for (AnnotationNode node : list) {
                for (String end : ends) {
                    if (node.desc.endsWith(end)) {
                        return node;
                    }
                }
            }
        }
        return null;
    }

    private static Object value(AnnotationNode node, String name) {
        for (int i = 0; node.values != null && i + 1 < node.values.size(); i += 2) {
            if (node.values.get(i).equals(name)) {
                return node.values.get(i + 1);
            }
        }
        return null;
    }
}
