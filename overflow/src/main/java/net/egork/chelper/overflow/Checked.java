package net.egork.chelper.overflow;

/**
 * The arithmetic of a class the {@link Agent} has rewritten: every operation that can leave the range of
 * its type is done here, and one that does throws an ArithmeticException that says what was computed.
 */
public final class Checked {
    private Checked() {
    }

    private static ArithmeticException over(String what, String type) {
        return new ArithmeticException(type + " overflow: " + what);
    }

    public static int add(int a, int b) {
        int result = a + b;
        if (((a ^ result) & (b ^ result)) < 0) {
            throw over(a + " + " + b, "int");
        }
        return result;
    }

    public static int sub(int a, int b) {
        int result = a - b;
        if (((a ^ b) & (a ^ result)) < 0) {
            throw over(a + " - " + b, "int");
        }
        return result;
    }

    public static int mul(int a, int b) {
        long result = (long) a * b;
        if ((int) result != result) {
            throw over(a + " * " + b, "int");
        }
        return (int) result;
    }

    public static int div(int a, int b) {
        if (a == Integer.MIN_VALUE && b == -1) {
            throw over(a + " / " + b, "int");
        }
        return a / b;
    }

    public static int neg(int a) {
        if (a == Integer.MIN_VALUE) {
            throw over("-(" + a + ")", "int");
        }
        return -a;
    }

    public static long add(long a, long b) {
        long result = a + b;
        if (((a ^ result) & (b ^ result)) < 0) {
            throw over(a + " + " + b, "long");
        }
        return result;
    }

    public static long sub(long a, long b) {
        long result = a - b;
        if (((a ^ b) & (a ^ result)) < 0) {
            throw over(a + " - " + b, "long");
        }
        return result;
    }

    public static long mul(long a, long b) {
        long result = a * b;
        // the upper half of the full product is all the sign of the lower one, or the product did not fit
        if (Math.multiplyHigh(a, b) != (result >> 63)) {
            throw over(a + " * " + b, "long");
        }
        return result;
    }

    public static long div(long a, long b) {
        if (a == Long.MIN_VALUE && b == -1) {
            throw over(a + " / " + b, "long");
        }
        return a / b;
    }

    public static long neg(long a) {
        if (a == Long.MIN_VALUE) {
            throw over("-(" + a + ")", "long");
        }
        return -a;
    }

    public static int toInt(long a) {
        if ((int) a != a) {
            throw over("(int) " + a, "int");
        }
        return (int) a;
    }

    public static int toByte(int a) {
        if ((byte) a != a) {
            throw over("(byte) " + a, "byte");
        }
        return (byte) a;
    }

    public static int toShort(int a) {
        if ((short) a != a) {
            throw over("(short) " + a, "short");
        }
        return (short) a;
    }

    public static int toChar(int a) {
        if ((char) a != a) {
            throw over("(char) " + a, "char");
        }
        return (char) a;
    }

    public static int toInt(double a) {
        // what is cut off is the fraction: -2147483648.5 is still an int; what is not a number is none
        if (a != a || a <= -2147483649.0 || a >= 2147483648.0) {
            throw over("(int) " + a, "int");
        }
        return (int) a;
    }

    public static long toLong(double a) {
        if (a != a || a < -9223372036854775808.0 || a >= 9223372036854775808.0) {
            throw over("(long) " + a, "long");
        }
        return (long) a;
    }

    public static int toInt(float a) {
        if (a != a || a <= -2147483649.0 || a >= 2147483648.0) {
            throw over("(int) " + a, "int");
        }
        return (int) a;
    }

    public static long toLong(float a) {
        if (a != a || a < -9223372036854775808.0 || a >= 9223372036854775808.0) {
            throw over("(long) " + a, "long");
        }
        return (long) a;
    }
}
