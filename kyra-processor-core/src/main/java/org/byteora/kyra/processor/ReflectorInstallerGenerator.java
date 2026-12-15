package org.byteora.kyra.processor;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import javax.lang.model.element.TypeElement;
import javax.lang.model.util.Elements;

/** Generates the service implementation from either processor's ordered index. */
public final class ReflectorInstallerGenerator {
    private ReflectorInstallerGenerator() {
    }

    public interface Registration {
        String typeName();
        String reflectorTypeName();
    }

    public static byte[] generate(String installerTypeName, Iterable<? extends Registration> registrations,
                                  Elements elements) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, AsmUtils.internalName(installerTypeName),
                null, "java/lang/Object", new String[]{"org/byteora/kyra/core/runtime/ReflectorInstaller"});
        writeNoArgConstructor(cw);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "install", "()V", null, null);
        mv.visitCode();
        for (Registration registration : registrations) {
            emitRegistration(mv, registration, elements);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static void writeNoArgConstructor(ClassWriter cw) {
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitRegistration(MethodVisitor mv, Registration registration, Elements elements) {
        // Resolve nested types to binary names, but retain unresolved incremental index entries.
        TypeElement type = elements.getTypeElement(registration.typeName());
        String internalName = type == null ? AsmUtils.internalName(registration.typeName()) : AsmUtils.internalName(type);
        mv.visitLdcInsn(Type.getObjectType(internalName));
        String reflectorName = AsmUtils.internalName(registration.reflectorTypeName());
        mv.visitTypeInsn(Opcodes.NEW, reflectorName);
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, reflectorName, "<init>", "()V", false);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/byteora/kyra/core/runtime/ReflectorRegistry",
                "register", "(Ljava/lang/Class;Lorg/byteora/kyra/core/runtime/Reflector;)V", false);
    }
}
