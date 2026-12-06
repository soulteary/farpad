package io.github.soulteary.farpad;

import android.content.Intent;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30, 36}, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class DeskServiceTest {
    @Test public void onlyStartedListenersReceiveQueuedServiceChanges() {
        ServiceController<DeskService> controller = Robolectric.buildService(DeskService.class).create();
        DeskService service = controller.get();
        List<DeskService> firstUpdates = new ArrayList<>(), secondUpdates = new ArrayList<>();
        Runnable first = () -> firstUpdates.add(DeskService.get());
        Runnable second = () -> secondUpdates.add(DeskService.get());
        DeskService.addStateListener(first);
        DeskService.addStateListener(second);
        try {
            service.onServiceConnected();
            assertTrue(firstUpdates.isEmpty());
            DeskService.removeStateListener(second);
            DeskService.addStateListener(second);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(Collections.singletonList(service), firstUpdates);
            assertTrue(secondUpdates.isEmpty());

            service.onUnbind(new Intent());
            shadowOf(Looper.getMainLooper()).idle();
            service.onServiceConnected();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(Arrays.asList(service, null, service), firstUpdates);
            assertEquals(Arrays.asList(null, service), secondUpdates);
        } finally {
            DeskService.removeStateListener(first);
            DeskService.removeStateListener(second);
            controller.destroy();
        }
    }
}
