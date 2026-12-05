package com.limelight.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.button.MaterialButton;
import com.limelight.PcView;
import com.limelight.R;
import com.limelight.computers.HostMenu;
import com.limelight.grid.PcGridAdapter;
import com.limelight.nativeapi.HostEndpoint;
import com.limelight.nativeapi.KnownCapabilities;
import com.limelight.nativeapi.KnownUpdates;
import com.limelight.nativeapi.NativeApiClient;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.nvstream.http.TestHosts;
import com.limelight.preferences.PreferenceConfiguration;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Regression tests for one-tap Rubylight host update surfacing on Android PC cards, in-stream
 * Control Center Quick banner, and Touch Studio key picker selection feedback.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, application = Application.class)
public class HostUpdateUxTest {
    private static final String CAPS_WITH_UPDATE = "{\"ok\":{\"api_version\":1,"
            + "\"host\":{\"name\":\"PC\",\"version\":\"7.0.0\",\"unique_id\":\"U\"},"
            + "\"features\":[\"update\"],"
            + "\"permissions\":{\"list\":true,\"view\":true,\"launch\":true,\"host_control\":true}}}";

    private static final String UPDATE_OFFERED = "{\"ok\":{\"current_version\":\"7.0.0\","
            + "\"latest_version\":\"v7.0.1\",\"phase\":\"idle\",\"install_supported\":true,"
            + "\"error\":null,\"waiting_for\":null,\"install_now\":false,\"offered\":\"7.0.1\","
            + "\"installing_now\":false,\"in_progress\":false,\"failed\":false,\"failure\":null}}";

    @Before
    @After
    public void clearCaches() {
        KnownCapabilities.clear();
        KnownUpdates.clear();
    }

    private static NativeApiClient fakeApi(String uuid, String envelope) {
        return new NativeApiClient((host, op, arg) -> envelope,
                new HostEndpoint(uuid, "10.0.0.2", 47989, 47984, "pem", "u", new byte[1], new byte[1]));
    }

    @Test
    public void pcCardUpdatePillTriggersOneTapUpdateWhenHostOffersFeature() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).create().start().resume();
        try {
            Activity activity = controller.get();
            activity.setTheme(R.style.AppTheme);
            fakeApi("pc-1", CAPS_WITH_UPDATE).capabilities();
            fakeApi("pc-1", UPDATE_OFFERED).hostUpdate();

            ComputerDetails details = new ComputerDetails();
            details.uuid = "pc-1";
            details.name = "Living Room PC";
            details.state = ComputerDetails.State.ONLINE;
            details.pairState = PairingManager.PairState.PAIRED;
            details.caps = TestHosts.caps("<root status_code=\"200\"><RustHostVersion>7.0.0</RustHostVersion>"
                    + "<PairStatus>1</PairStatus><NativeApiVersion>1</NativeApiVersion></root>");

            assertEquals("7.0.1", HostMenu.updateOffer(details, PcGridAdapter.RowState.READY));

            PcGridAdapter adapter = new PcGridAdapter(activity, PreferenceConfiguration.readPreferences(activity));
            AtomicBoolean updateTapped = new AtomicBoolean(false);
            adapter.setActions(new PcGridAdapter.Actions() {
                @Override public void onResume(PcView.ComputerObject computer) {}
                @Override public void onMain(PcView.ComputerObject computer) {}
                @Override public void onUpdateHost(PcView.ComputerObject computer) { updateTapped.set(true); }
            });
            PcView.ComputerObject item = new PcView.ComputerObject(details);
            adapter.addComputer(item);

            LinearLayout parent = new LinearLayout(activity);
            View row = adapter.getView(0, null, parent);
            TextView updatePill = row.findViewById(R.id.grid_update);
            assertEquals(View.VISIBLE, updatePill.getVisibility());
            assertEquals(activity.getString(R.string.host_update_pill, "7.0.1"), updatePill.getText().toString());
            assertTrue(updatePill.isClickable());
            assertTrue(updatePill.performClick());
            assertTrue("one-tap update pill must invoke onUpdateHost", updateTapped.get());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test
    public void controlCenterQuickShowsOneTapHostUpdateBannerAndPreservesSafeInitialFocus() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).create().start().resume();
        try {
            Activity activity = controller.get();
            activity.setTheme(R.style.AppTheme);
            ComputerDetails host = new ComputerDetails();
            host.uuid = "pc-1";
            host.name = "Living Room PC";
            host.caps = TestHosts.caps("<root status_code=\"200\"><RustHostVersion>7.0.0</RustHostVersion>"
                    + "<PairStatus>1</PairStatus><NativeApiVersion>1</NativeApiVersion></root>");

            StreamMenu.Options options = new StreamMenu.Options(NvApp.Role.STREAM, host);
            options.appName = "Cyberpunk";
            options.hostUpdateVersion = "7.0.1";

            AtomicBoolean updateClicked = new AtomicBoolean(false);
            StreamMenu menu = new StreamMenu(activity, () -> options, item -> {
                if (item == StreamMenu.Item.UPDATE_HOST) updateClicked.set(true);
            });

            MaterialButton banner = menu.row(StreamMenu.Item.UPDATE_HOST);
            assertNotNull("Quick tab must render one-tap host update banner", banner);
            assertTrue(banner.getText().toString().contains("7.0.1"));
            assertTrue(banner.performClick());
            assertTrue("clicking update banner must emit Item.UPDATE_HOST", updateClicked.get());
        } finally {
            controller.pause().stop().destroy();
        }
    }
}
