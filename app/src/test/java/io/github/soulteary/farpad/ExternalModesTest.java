package io.github.soulteary.farpad;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.view.Display;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDisplayManager;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30, 36}, manifest = Config.NONE)
public final class ExternalModesTest {
    private static final String NAME = "Desk monitor / 外屏";
    private Display display;

    private static Display.Mode mode(int id, int width, int height, float hz) {
        return ReflectionHelpers.callConstructor(Display.Mode.class, from(int.class, id),
                from(int.class, width), from(int.class, height), from(float.class, hz));
    }

    private ExternalModes.Session connect(int uhdId, int qhdId) {
        Context app = RuntimeEnvironment.getApplication();
        int id = ShadowDisplayManager.addDisplay("w1920dp-h1080dp-mdpi", NAME);
        display = app.getSystemService(DisplayManager.class).getDisplay(id);
        shadowOf(display).setFlags(Display.FLAG_PRESENTATION);
        // Keep the current framework mode in the advertised list as real displays do.
        ShadowDisplayManager.setSupportedModes(id, display.getMode(),
                mode(uhdId, 3840, 2160, 30), mode(qhdId, 2560, 1440, 60));
        return ExternalModes.select(app, display);
    }

    @After public void disconnect() {
        if (display == null) return;
        int id = display.getDisplayId();
        ShadowDisplayManager.removeDisplay(id);
        display = null;
    }

    @Test public void fluidPrefersRefreshAndManualChoiceSurvivesRenumberedModes() {
        ExternalModes.Session session = connect(11, 17);
        assertTrue(session.isFluid());
        assertEquals(17, ExternalModes.preferredMode(display));

        assertTrue(session.request(mode(11, 3840, 2160, 30)));
        assertFalse(session.isFluid());
        assertEquals(11, ExternalModes.preferredMode(display));
        DisplayModeFile profile = new DisplayModeFile(RuntimeEnvironment.getApplication(), NAME);
        assertEquals("3840 2160 30.0", profile.read());

        disconnect();
        // The external display now reuses the old 4K ID for its 1440p mode.
        session = connect(29, 11);
        assertFalse(session.isFluid());
        assertEquals(29, ExternalModes.preferredMode(display));
        assertFalse(session.request(mode(11, 3840, 2160, 30)));
        assertEquals(29, ExternalModes.preferredMode(display));

        assertTrue(session.requestFluid());
        assertTrue(session.isFluid());
        assertEquals(11, ExternalModes.preferredMode(display));
        assertEquals("fluid", profile.read());
    }

    @Test public void readsExistingExternalSystemAndFluidRecords() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        File profile = new File(app.getExternalFilesDir("display-modes"), Uri.encode(NAME) + ".mode");
        Files.write(profile.toPath(), "system\n".getBytes(StandardCharsets.UTF_8));
        ExternalModes.Session session = connect(7, 8);
        assertFalse(session.isFluid());
        assertEquals(0, ExternalModes.preferredMode(display));

        disconnect();
        Files.write(profile.toPath(), "fluid\n".getBytes(StandardCharsets.UTF_8));
        session = connect(7, 8);
        assertTrue(session.isFluid());
        assertEquals(8, ExternalModes.preferredMode(display));

        assertTrue(session.request(null));
        assertEquals(0, ExternalModes.preferredMode(display));
        assertEquals("system", new DisplayModeFile(app, NAME).read());
    }
}
