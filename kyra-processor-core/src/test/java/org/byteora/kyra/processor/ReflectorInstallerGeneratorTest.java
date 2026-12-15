package org.byteora.kyra.processor;

import com.sun.source.util.JavacTask;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReflectorInstallerGeneratorTest {
    @Test
    void keepsUnresolvedIndexEntriesAndUsesBinaryNamesForNestedTypes() throws Exception {
        var source = new SimpleJavaFileObject(URI.create("string:///demo/Outer.java"), SimpleJavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return "package demo; public class Outer { public static class Inner {} }";
            }
        };
        var compiler = ToolProvider.getSystemJavaCompiler();
        byte[] bytes;
        try (var files = compiler.getStandardFileManager(null, null, null)) {
            var task = (JavacTask) compiler.getTask(null, files, null, List.of("-proc:none"), null, List.of(source));
            task.analyze();
            bytes = ReflectorInstallerGenerator.generate("gen.DemoInstaller", List.of(
                    new Entry("missing.Previous", "missing.gen.PreviousReflector"),
                    new Entry("demo.Outer.Inner", "demo.gen.Outer_InnerReflector")
            ), task.getElements());
        }
        var literals = new ArrayList<String>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if (!name.equals("install")) {
                    return null;
                }
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitLdcInsn(Object value) {
                        literals.add(((Type) value).getInternalName());
                    }
                };
            }
        }, 0);
        assertEquals(List.of("missing/Previous", "demo/Outer$Inner"), literals);
    }

    private record Entry(String typeName, String reflectorTypeName) implements ReflectorInstallerGenerator.Registration {}
}
