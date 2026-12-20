package de.legoshi.parkourcalc.gpu;

import org.junit.Test;

import static org.junit.Assert.*;
public final class RustPhysicsShadowTest {

    @Test
    public void rejectsInvalidInputLayoutsBeforeLoadingNativeCode() {
        try {
            RustPhysicsShadow.predictDryAirTick(new double[8], new double[40], new double[0]);
            fail("Expected invalid state length to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("state"));
        }

        try {
            RustPhysicsShadow.predictDryAirTick(new double[9], new double[39], new double[0]);
            fail("Expected invalid options length to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("options"));
        }

        try {
            RustPhysicsShadow.predictDryAirTick(
                    new double[9], new double[40], new double[0], new double[5]);
            fail("Expected incomplete step collision box to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("stepCollisionBoxes"));
        }
    }

    @Test
    public void predictsOneDryAirTickThroughJniWhenNativeLibraryIsAvailable() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(java.util.Locale.ROOT);
        boolean linuxX64 = os.contains("linux") && ("amd64".equals(arch) || "x86_64".equals(arch));
        if (!linuxX64) {
            return; // Native packaging is intentionally limited to Linux x86_64.
        }
        assertTrue("Linux x86_64 native resource must be packaged and loadable",
                RustPathfinderRanking.ensureNativeLoaded());

        double[] state = {
                0.0, 0.0, 0.0,
                -0.3, 0.0, -0.3,
                0.3, 1.8, 0.3
        };
        double[] options = new double[RustPhysicsShadow.OPTIONS_LENGTH];
        options[2] = 1.0;       // forward movement input
        options[3] = 0.0;       // yaw
        options[6] = 0.42;      // jump strength
        options[7] = 1.0;       // block jump factor
        options[8] = -1.0;      // no Jump Boost
        options[10] = 0.1;      // movement speed
        options[11] = 0.02;     // flying speed while airborne
        options[12] = 0.6;      // block friction (unused while airborne)
        options[13] = 1.0;      // friction modifier
        options[14] = 0.08;     // gravity
        options[17] = 1.0;      // air drag modifier
        options[19] = -1.0;     // no Levitation
        options[21] = 0.6;      // max step height
        options[30] = 1.0;      // support chunk loaded
        options[31] = 64.0;     // player Y
        options[32] = -64.0;    // minimum build height
        options[33] = 1.0;      // block speed factor
        options[35] = 0.0;      // entity bounciness
        options[38] = 0.0;      // block bounciness
        options[39] = 1.0;      // living entity
        double[] result = RustPhysicsShadow.predictDryAirTick(state, options, new double[0], new double[0]);

        assertNotNull(result);
        assertEquals(RustPhysicsShadow.RESULT_LENGTH, result.length);
        assertEquals(0.0, result[RustPhysicsShadow.RESULT_VX], 1.0e-12);
        assertEquals(-0.08 * (double) 0.98f, result[RustPhysicsShadow.RESULT_VY], 1.0e-10);
        double vanillaAirSpeed = (double) 0.02f;
        assertEquals(vanillaAirSpeed * (double) 0.91f,
                result[RustPhysicsShadow.RESULT_VZ], 1.0e-12);
        assertEquals(vanillaAirSpeed, result[RustPhysicsShadow.RESULT_REQUESTED_Z], 0.0);
        assertEquals(vanillaAirSpeed, result[RustPhysicsShadow.RESULT_RESOLVED_Z], 0.0);
        assertEquals(0.0, result[RustPhysicsShadow.RESULT_HORIZONTAL_COLLISION], 0.0);
        assertEquals(0.0, result[RustPhysicsShadow.RESULT_VERTICAL_COLLISION], 0.0);
    }

    @Test
    public void secondStepCollisionQueryCanDiscoverAnOverheadBlock() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(java.util.Locale.ROOT);
        boolean linuxX64 = os.contains("linux") && ("amd64".equals(arch) || "x86_64".equals(arch));
        if (!linuxX64) {
            return;
        }
        assertTrue("Linux x86_64 native resource must be packaged and loadable",
                RustPathfinderRanking.ensureNativeLoaded());

        double[] state = {
                0.0, 0.0, 0.0,
                -0.8, 0.0, 0.2,
                -0.2, 1.8, 0.8
        };
        double[] options = new double[RustPhysicsShadow.OPTIONS_LENGTH];
        options[0] = 1.0;       // strafe east
        options[4] = 1.0;       // on ground
        options[10] = 1.0;      // movement speed
        options[11] = 0.02;     // flying speed
        options[12] = 0.6;      // block friction: 1.0 remains 1.0 after ground scaling
        options[13] = 1.0;
        options[14] = 0.0;      // gravity disabled for this collision fixture
        options[17] = 1.0;
        options[19] = -1.0;
        options[21] = 0.6;      // maximum step height
        options[30] = 1.0;
        options[31] = 64.0;
        options[32] = -64.0;
        options[33] = 1.0;
        options[35] = 0.0;
        options[38] = 0.0;
        options[39] = 1.0;

        double[] slab = {0.0, 0.0, 0.0, 1.0, 0.5, 1.0};
        double[] initialQuery = slab;
        double[] stepQuery = {
                0.0, 0.0, 0.0, 1.0, 0.5, 1.0,
                0.0, 2.0, 0.0, 1.0, 2.5, 1.0
        };

        double[] result = RustPhysicsShadow.predictDryAirTick(
                state, options, initialQuery, stepQuery);
        assertNotNull(result);
        assertEquals(0.2, result[RustPhysicsShadow.RESULT_RESOLVED_X], 1.0e-12);
        assertEquals(0.0, result[RustPhysicsShadow.RESULT_RESOLVED_Y], 1.0e-12);
        assertEquals(1.0, result[RustPhysicsShadow.RESULT_HORIZONTAL_COLLISION], 0.0);
    }
}
