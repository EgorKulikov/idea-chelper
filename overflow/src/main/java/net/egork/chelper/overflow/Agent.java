package net.egork.chelper.overflow;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Has integer overflow fail a test: given to the JVM of a test run as {@code -javaagent:<this jar>}, it
 * rewrites the classes of the solution, and of what the solution uses, as they are loaded, so that the
 * arithmetic of int and long and the casts to a narrower type are done by {@link Checked}, which throws
 * where the result does not fit. Addition, subtraction, multiplication, division, negation and
 * {@code ++}/{@code +=} on a variable are checked; shifts and the bitwise operations are not, they have
 * no overflow.
 *
 * <p>Not rewritten: the classes of Java itself and of Kotlin, the tester, and the packages named in the
 * argument of the agent, prefixes separated by commas ({@code =com.fasterxml.jackson.,org.example.}).
 */
public final class Agent {
    private Agent() {
    }

    /** What is never rewritten, as the JVM names classes. */
    private static final String[] LEFT_ALONE = {"java/", "javax/", "jdk/", "sun/", "com/sun/", "kotlin/", "kotlinx/",
        "net/egork/chelper/", "org/objectweb/asm/", "com/fasterxml/jackson/"};

    private static final String CHECKED = "net/egork/chelper/overflow/Checked";

    public static void premain(String arguments, Instrumentation instrumentation) {
        List<String> left = new ArrayList<>(Arrays.asList(LEFT_ALONE));
        if (arguments != null) {
            for (String prefix : arguments.split(",")) {
                if (!prefix.trim().isEmpty()) {
                    left.add(prefix.trim().replace('.', '/'));
                }
            }
        }
        instrumentation.addTransformer(new Rewriter(left.toArray(new String[0])));
    }

    private static final class Rewriter implements ClassFileTransformer {
        private final String[] left;
        private boolean told;

        Rewriter(String[] left) {
            this.left = left;
        }

        @Override
        public byte[] transform(ClassLoader loader, String name, Class<?> redefined, ProtectionDomain domain, byte[] bytes) {
            // a class of the JVM itself could not call Checked, which it does not see
            if (loader == null || name == null) {
                return null;
            }
            for (String prefix : left) {
                if (name.startsWith(prefix)) {
                    return null;
                }
            }
            try {
                return rewritten(bytes);
            } catch (Throwable problem) {
                // The class is left as it is, and that is said once: a Java that is newer than what reads
                // the classes here is the likely reason, and every class would say the same
                synchronized (this) {
                    if (!told) {
                        told = true;
                        System.err.println("CHelper: integer overflow is not checked in " + name.replace('/', '.') +
                            ", and maybe in other classes: " + problem);
                    }
                }
                return null;
            }
        }
    }

    /** The class with its arithmetic done by {@link Checked}. */
    static byte[] rewritten(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        // The sizes of the stacks are computed anew, a call takes what the operation took and iinc needs
        // two places more; the frames stay as they are: no jump and no variable is added or removed
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                MethodVisitor method = super.visitMethod(access, name, descriptor, signature, exceptions);
                return method == null ? null : new Method(method);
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

        /** {@code i++}, {@code i += 5}: the variable is loaded, added to and stored. */
        @Override
        public void visitIincInsn(int variable, int increment) {
            super.visitVarInsn(Opcodes.ILOAD, variable);
            super.visitLdcInsn(increment);
            call("add", "(II)I");
            super.visitVarInsn(Opcodes.ISTORE, variable);
        }
    }
}
