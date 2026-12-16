package net.egork.chelper.overflow;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/**
 * Rewrites a class so that its arithmetic is done by {@link Checked}: addition, subtraction,
 * multiplication, division and negation of int and long, {@code ++}, {@code --}, {@code +=} and
 * {@code -=} of an int variable, and the casts long to int, int to byte, short and char, double and float
 * to int and long. Shifts and the bitwise operations are not checked, they have no overflow; neither is
 * what the compiler has computed itself, an expression of constants.
 *
 * <p>Left as they are:
 * <ul>
 * <li>the classes of Java itself and of Kotlin, a class that Kotlin compiled (what it compiles to has
 * arithmetic of its own making in it), the tester, and the classes named to the agent;</li>
 * <li>the method {@code hashCode()} of any class: a hash is meant to wrap;</li>
 * <li>a class whose loader does not see {@link Checked}, which it would have to call;</li>
 * <li>a class that cannot be rewritten: one of a Java newer than the library here reads, or one with a
 * method that would not fit in a method any more. That is said on the standard error, class by class,
 * for the first ones.</li>
 * </ul>
 *
 * <p>Loaded by a loader of its own, see {@link Agent}: the {@link Checked} of the program is another
 * class than the one this loader would give, and is handed over.
 */
public final class Rewriter implements ClassFileTransformer {
    /** What is never rewritten, as the JVM names classes. */
    private static final String[] LEFT_ALONE = {"java/", "javax/", "jdk/", "sun/", "com/sun/", "kotlin/", "kotlinx/",
        // the tester, package by package: a library may well be in a package beside them
        "net/egork/chelper/tester/", "net/egork/chelper/checkers/", "net/egork/chelper/task/", "net/egork/chelper/util/",
        "net/egork/chelper/overflow/", "com/fasterxml/jackson/"};

    private static final String CHECKED = "net/egork/chelper/overflow/Checked";

    /** How many classes that are not checked are told of one by one. */
    private static final int TOLD = 10;

    private final String[] left;
    private final Class<?> checked;
    private int told;

    public Rewriter(String[] left, Class<?> checked) {
        this.left = left;
        this.checked = checked;
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> redefined, ProtectionDomain domain, byte[] bytes) {
        // a class of the JVM itself could not call Checked, which it does not see
        if (loader == null || name == null) {
            return null;
        }
        for (String prefix : LEFT_ALONE) {
            if (name.startsWith(prefix)) {
                return null;
            }
        }
        for (String prefix : left) {
            if (name.startsWith(prefix)) {
                return null;
            }
        }
        try {
            if (!sees(loader)) {
                tell(name, "its class loader does not see the class that checks");
                return null;
            }
            return rewritten(bytes);
        } catch (Throwable problem) {
            tell(name, problem.toString());
            return null;
        }
    }

    /**
     * Whether a class of that loader can call {@link Checked}: the one of the program, and no other. Asked
     * for every class: a loader remembers what it has loaded, and two loaders may be equal and not the same.
     */
    private boolean sees(ClassLoader loader) {
        try {
            return Class.forName(checked.getName(), false, loader) == checked;
        } catch (Throwable none) {
            return false;
        }
    }

    private synchronized void tell(String name, String why) {
        told++;
        if (told <= TOLD) {
            System.err.println("CHelper: integer overflow is not checked in " + name.replace('/', '.') + ": " + why);
        } else if (told == TOLD + 1) {
            System.err.println("CHelper: integer overflow is not checked in other classes either");
        }
    }

    /** The class with its arithmetic done by {@link Checked}. */
    static byte[] rewritten(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        // The sizes of the stacks are computed anew, a call takes what the operation took and a variable
        // that is added to needs two places; the frames stay as they are: no jump and no variable is
        // added or removed
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            /** Whether Kotlin compiled the class: it says so before the first method. */
            private boolean kotlin;

            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                kotlin |= descriptor.equals("Lkotlin/Metadata;");
                return super.visitAnnotation(descriptor, visible);
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                MethodVisitor method = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (method == null || kotlin || (name.equals("hashCode") && descriptor.equals("()I"))) {
                    return method;
                }
                return new Method(method);
            }
        }, 0);
        return writer.toByteArray();
    }

    private static final class Method extends MethodVisitor {
        Method(MethodVisitor next) {
            super(Opcodes.ASM9, next);
        }

        private void call(String name, String descriptor) {
            super.visitMethodInsn(Opcodes.INVOKESTATIC, CHECKED, name, descriptor, false);
        }

        @Override
        public void visitInsn(int opcode) {
            switch (opcode) {
                case Opcodes.IADD: call("add", "(II)I"); break;
                case Opcodes.ISUB: call("sub", "(II)I"); break;
                case Opcodes.IMUL: call("mul", "(II)I"); break;
                case Opcodes.IDIV: call("div", "(II)I"); break;
                case Opcodes.INEG: call("neg", "(I)I"); break;
                case Opcodes.LADD: call("add", "(JJ)J"); break;
                case Opcodes.LSUB: call("sub", "(JJ)J"); break;
                case Opcodes.LMUL: call("mul", "(JJ)J"); break;
                case Opcodes.LDIV: call("div", "(JJ)J"); break;
                case Opcodes.LNEG: call("neg", "(J)J"); break;
                case Opcodes.L2I: call("toInt", "(J)I"); break;
                case Opcodes.I2B: call("toByte", "(I)I"); break;
                case Opcodes.I2S: call("toShort", "(I)I"); break;
                case Opcodes.I2C: call("toChar", "(I)I"); break;
                case Opcodes.D2I: call("toInt", "(D)I"); break;
                case Opcodes.D2L: call("toLong", "(D)J"); break;
                case Opcodes.F2I: call("toInt", "(F)I"); break;
                case Opcodes.F2L: call("toLong", "(F)J"); break;
                default: super.visitInsn(opcode);
            }
        }

        /** {@code i++}, {@code i -= 5}: the variable is loaded, added to or subtracted from, and stored. */
        @Override
        public void visitIincInsn(int variable, int increment) {
            super.visitVarInsn(Opcodes.ILOAD, variable);
            // (what is added is 16 bits at most: its negative is an int like any other)
            super.visitLdcInsn(Math.abs(increment));
            call(increment < 0 ? "sub" : "add", "(II)I");
            super.visitVarInsn(Opcodes.ISTORE, variable);
        }
    }
}
