package de.legoshi.parkourcalc.gpu;

import de.legoshi.parkourcalc.core.PathfinderAccelerator;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

public final class OpenGlPathfinderRanking {

    private static final int GL_COMPUTE_SHADER = 0x91B9;
    private static final int GL_COMPILE_STATUS = 0x8B81;
    private static final int GL_LINK_STATUS = 0x8B82;
    private static final int GL_SHADER_STORAGE_BUFFER = 0x90D2;
    private static final int GL_DYNAMIC_DRAW = 0x88E8;
    private static final int GL_SHADER_STORAGE_BARRIER_BIT = 0x2000;
    private static final int GL_BUFFER_UPDATE_BARRIER_BIT = 0x0200;
    private static final int WORKGROUP_SIZE = 64;

    private static final String SHADER = "#version 430\n"
            + "layout(local_size_x = 64) in;\n"
            + "layout(std430, binding = 0) readonly buffer Features { float f[]; };\n"
            + "layout(std430, binding = 1) writeonly buffer Scores { float s[]; };\n"
            + "uniform int count;\n"
            + "void main() {\n"
            + "  uint i = gl_GlobalInvocationID.x;\n"
            + "  if (i >= uint(count)) return;\n"
            + "  uint o = i * 6u;\n"
            + "  float dx = f[o], dy = f[o + 1u], dz = f[o + 2u];\n"
            + "  float h = sqrt(dx * dx + dz * dz);\n"
            + "  float toward = h > 0.000001 ? (f[o + 3u] * dx + f[o + 4u] * dz) / h : 0.0;\n"
            + "  float px = dx - f[o + 3u] * f[o + 5u];\n"
            + "  float pz = dz - f[o + 4u] * f[o + 5u];\n"
            + "  s[i] = 0.35 * (dx * dx + 2.0 * dy * dy + dz * dz)"
            + " + 0.65 * (px * px + 2.0 * dy * dy + pz * pz) - 0.6 * toward;\n"
            + "}\n";

    public static final class Factory implements PathfinderAccelerator.Factory {
        @Override
        public PathfinderAccelerator.Scorer open() {
            return new OpenGlScorer();
        }

        @Override
        public String describe() {
            return "OpenGL 4.3 compute ranking";
        }
    }

    private static final class OpenGlScorer implements PathfinderAccelerator.Scorer {
        private final int program;
        private final int uniformCount;
        private final int inputBuffer;
        private final int outputBuffer;
        private boolean closed;

        OpenGlScorer() {
            int shader = 0;
            int linkedProgram = 0;
            int input = 0;
            int output = 0;
            try {
                shader = (Integer) call("org.lwjgl.opengl.GL20", "glCreateShader", GL_COMPUTE_SHADER);
                call("org.lwjgl.opengl.GL20", "glShaderSource", shader, SHADER);
                call("org.lwjgl.opengl.GL20", "glCompileShader", shader);
                if ((Integer) call("org.lwjgl.opengl.GL20", "glGetShaderi", shader, GL_COMPILE_STATUS) == 0) {
                    throw new IllegalStateException("OpenGL compute shader compilation failed: "
                            + infoLog("glGetShaderInfoLog", shader));
                }

                linkedProgram = (Integer) call("org.lwjgl.opengl.GL20", "glCreateProgram");
                call("org.lwjgl.opengl.GL20", "glAttachShader", linkedProgram, shader);
                call("org.lwjgl.opengl.GL20", "glLinkProgram", linkedProgram);
                if ((Integer) call("org.lwjgl.opengl.GL20", "glGetProgrami", linkedProgram, GL_LINK_STATUS) == 0) {
                    throw new IllegalStateException("OpenGL compute program linking failed: "
                            + infoLog("glGetProgramInfoLog", linkedProgram));
                }
                call("org.lwjgl.opengl.GL20", "glDeleteShader", shader);
                shader = 0;

                int count = (Integer) call("org.lwjgl.opengl.GL20", "glGetUniformLocation", linkedProgram, "count");
                if (count < 0) throw new IllegalStateException("OpenGL compute shader has no count uniform");
                input = (Integer) call("org.lwjgl.opengl.GL15", "glGenBuffers");
                output = (Integer) call("org.lwjgl.opengl.GL15", "glGenBuffers");
                this.program = linkedProgram;
                this.uniformCount = count;
                this.inputBuffer = input;
                this.outputBuffer = output;
            } catch (RuntimeException | LinkageError e) {
                if (shader != 0) callQuietly("org.lwjgl.opengl.GL20", "glDeleteShader", shader);
                if (linkedProgram != 0) callQuietly("org.lwjgl.opengl.GL20", "glDeleteProgram", linkedProgram);
                if (input != 0) callQuietly("org.lwjgl.opengl.GL15", "glDeleteBuffers", input);
                if (output != 0) callQuietly("org.lwjgl.opengl.GL15", "glDeleteBuffers", output);
                throw e;
            }
        }

        @Override
        public void score(float[] features, float[] scores) {
            if (closed) throw new IllegalStateException("Pathfinder OpenGL scorer is closed");
            if (features.length % 6 != 0 || scores.length != features.length / 6) {
                throw new IllegalArgumentException("Invalid Pathfinder scoring buffer sizes");
            }
            if (scores.length == 0) return;

            int target = GL_SHADER_STORAGE_BUFFER;
            try {
                call("org.lwjgl.opengl.GL20", "glUseProgram", program);
                call("org.lwjgl.opengl.GL20", "glUniform1i", uniformCount, scores.length);
                call("org.lwjgl.opengl.GL15", "glBindBuffer", target, inputBuffer);
                call("org.lwjgl.opengl.GL15", "glBufferData", target, direct(features), GL_DYNAMIC_DRAW);
                call("org.lwjgl.opengl.GL30", "glBindBufferBase", target, 0, inputBuffer);
                call("org.lwjgl.opengl.GL15", "glBindBuffer", target, outputBuffer);
                call("org.lwjgl.opengl.GL15", "glBufferData", target,
                        (long) scores.length * Float.BYTES, GL_DYNAMIC_DRAW);
                call("org.lwjgl.opengl.GL30", "glBindBufferBase", target, 1, outputBuffer);
                call("org.lwjgl.opengl.GL43", "glDispatchCompute",
                        (scores.length + WORKGROUP_SIZE - 1) / WORKGROUP_SIZE, 1, 1);
                call("org.lwjgl.opengl.GL42", "glMemoryBarrier",
                        GL_SHADER_STORAGE_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT);
                call("org.lwjgl.opengl.GL15", "glBindBuffer", target, outputBuffer);
                FloatBuffer output = direct(scores.length);
                call("org.lwjgl.opengl.GL15", "glGetBufferSubData", target, 0L, output);
                output.get(scores);
            } finally {
                callQuietly("org.lwjgl.opengl.GL15", "glBindBuffer", target, 0);
                callQuietly("org.lwjgl.opengl.GL20", "glUseProgram", 0);
            }
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            call("org.lwjgl.opengl.GL15", "glDeleteBuffers", inputBuffer);
            call("org.lwjgl.opengl.GL15", "glDeleteBuffers", outputBuffer);
            call("org.lwjgl.opengl.GL20", "glDeleteProgram", program);
        }

        private String infoLog(String method, int object) {
            try {
                return (String) call("org.lwjgl.opengl.GL20", method, object, 8192);
            } catch (IllegalStateException unavailableOverload) {
                return (String) call("org.lwjgl.opengl.GL20", method, object);
            }
        }
    }

    private static FloatBuffer direct(float[] values) {
        FloatBuffer buffer = ByteBuffer.allocateDirect(values.length * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        buffer.put(values).flip();
        return buffer;
    }

    private static FloatBuffer direct(int size) {
        return ByteBuffer.allocateDirect(size * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    private static Object call(String className, String methodName, Object... args) {
        try {
            Class<?> type = Class.forName(className);
            for (Method method : type.getMethods()) {
                if (!method.getName().equals(methodName) || method.getParameterTypes().length != args.length) continue;
                Class<?>[] parameters = method.getParameterTypes();
                boolean matches = true;
                for (int i = 0; i < parameters.length; i++) {
                    if (!compatible(parameters[i], args[i])) {
                        matches = false;
                        break;
                    }
                }
                if (!matches) continue;
                return method.invoke(null, args);
            }
            throw new IllegalStateException("OpenGL method not available: " + className + "." + methodName);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("OpenGL compute is unavailable in this runtime: " + className, e);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot access OpenGL method: " + methodName, e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            if (cause instanceof LinkageError) throw (LinkageError) cause;
            throw new IllegalStateException("OpenGL call failed: " + methodName, cause);
        }
    }

    private static boolean compatible(Class<?> parameter, Object value) {
        if (value == null) return !parameter.isPrimitive();
        if (!parameter.isPrimitive()) return parameter.isInstance(value);
        return (parameter == int.class && value instanceof Integer)
                || (parameter == long.class && value instanceof Long)
                || (parameter == float.class && value instanceof Float)
                || (parameter == double.class && value instanceof Double)
                || (parameter == boolean.class && value instanceof Boolean);
    }

    private static void callQuietly(String className, String methodName, Object... args) {
        try {
            call(className, methodName, args);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    private OpenGlPathfinderRanking() {
    }
}
