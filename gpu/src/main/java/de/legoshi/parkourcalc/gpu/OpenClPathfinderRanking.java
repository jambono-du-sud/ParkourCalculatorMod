package de.legoshi.parkourcalc.gpu;

import de.legoshi.parkourcalc.core.PathfinderAccelerator;
import org.jocl.CL;
import org.jocl.Pointer;
import org.jocl.Sizeof;
import org.jocl.cl_kernel;
import org.jocl.cl_mem;
import org.jocl.cl_program;

public final class OpenClPathfinderRanking {

    public static final class Factory implements PathfinderAccelerator.Factory {
        private static final Object LOCK = new Object();
        private static OpenClContext context;
        private static cl_program program;

        @Override
        public PathfinderAccelerator.Scorer open() {
            synchronized (LOCK) {
                if (context == null) context = new OpenClContext();
                if (program == null) {
                    program = context.buildProgram(
                            "__kernel void rank(int count, __global const float *f, __global float *s) {"
                                    + " int i = get_global_id(0);"
                                    + " if (i >= count) return;"
                                    + " int o = i * 6;"
                                    + " float dx=f[o], dy=f[o+1], dz=f[o+2];"
                                    + " float h=sqrt(dx*dx+dz*dz);"
                                    + " float toward=h > 0.000001f ? (f[o+3]*dx+f[o+4]*dz)/h : 0.0f;"
                                    + " float px=dx-f[o+3]*f[o+5], pz=dz-f[o+4]*f[o+5];"
                                    + " s[i]=0.35f*(dx*dx+2.0f*dy*dy+dz*dz)"
                                    + "+0.65f*(px*px+2.0f*dy*dy+pz*pz)-0.6f*toward;"
                                    + " }");
                }
                return new OpenClScorer(context, program);
            }
        }

        @Override
        public String describe() {
            OpenClContext current = context;
            return current == null ? "OpenCL ranking available" : current.deviceName() + " (OpenCL ranking)";
        }
    }

    private static final class OpenClScorer implements PathfinderAccelerator.Scorer {
        private final OpenClContext context;
        private final cl_kernel kernel;
        private boolean closed;

        OpenClScorer(OpenClContext context, cl_program program) {
            this.context = context;
            this.kernel = CL.clCreateKernel(program, "rank", null);
        }

        @Override
        public void score(float[] features, float[] scores) {
            if (closed) throw new IllegalStateException("Pathfinder OpenCL scorer is closed");
            if (features.length % 6 != 0 || scores.length != features.length / 6) {
                throw new IllegalArgumentException("Invalid Pathfinder scoring buffer sizes");
            }
            if (scores.length == 0) return;

            cl_mem input = null;
            cl_mem output = null;
            try {
                input = CL.clCreateBuffer(context.context(), CL.CL_MEM_READ_ONLY | CL.CL_MEM_COPY_HOST_PTR,
                        (long) features.length * Sizeof.cl_float, Pointer.to(features), null);
                output = CL.clCreateBuffer(context.context(), CL.CL_MEM_WRITE_ONLY,
                        (long) scores.length * Sizeof.cl_float, null, null);
                CL.clSetKernelArg(kernel, 0, Sizeof.cl_int, Pointer.to(new int[]{scores.length}));
                CL.clSetKernelArg(kernel, 1, Sizeof.cl_mem, Pointer.to(input));
                CL.clSetKernelArg(kernel, 2, Sizeof.cl_mem, Pointer.to(output));
                CL.clEnqueueNDRangeKernel(context.queue(), kernel, 1, null,
                        new long[]{scores.length}, null, 0, null, null);
                CL.clEnqueueReadBuffer(context.queue(), output, CL.CL_TRUE, 0,
                        (long) scores.length * Sizeof.cl_float, Pointer.to(scores), 0, null, null);
            } finally {
                if (output != null) CL.clReleaseMemObject(output);
                if (input != null) CL.clReleaseMemObject(input);
            }
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            CL.clReleaseKernel(kernel);
        }
    }

    private OpenClPathfinderRanking() {
    }
}
