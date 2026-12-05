package com.limelight.nvstream.http;

import android.app.Application;

import com.limelight.nativeapi.NativeApiFixtures;
import com.limelight.nvstream.jni.NightjarHostsJni;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBuild;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class NvHTTPPairingTest {
    private static final String SERVER_INFO =
            "<root status_code=\"200\"><uniqueid>host-1</uniqueid><state>SUNSHINE_SERVER_FREE</state>"
                    + "<PairStatus>0</PairStatus><appversion>7.1.431.-1</appversion></root>";

    @Test
    public void pairingRequestsPreserveDeviceNamesWithoutAddingQueryParameters() throws Exception {
        try (TestHttpServer server = new TestHttpServer(req -> {
            if ("/serverinfo".equals(req.path)) {
                return TestHttpServer.Response.xml(200, SERVER_INFO);
            }
            return TestHttpServer.Response.xml(200, "<root status_code=\"200\"><paired>0</paired></root>");
        })) {
            for (String model : new String[] {"Odin2 Portal", "SM-F956B", "München's handheld",
                    "Model &uniqueid=other+50%#"}) {
                ShadowBuild.setModel(model);
                NvHTTP http = server.newClient("client", false, NativeApiFixtures.crypto());
                int before = server.requests().size();
                JSONObject pinRes = new JSONObject(NightjarHostsJni.hostFlowPair(
                        http.httpHandle(), 0, 0, "0042", "", "", false, false));
                JSONObject otpRes = new JSONObject(NightjarHostsJni.hostFlowPair(
                        http.httpHandle(), 0, 1, "0042", "secret", "", false, false));
                assertFalse(pinRes.optBoolean("ok"));
                assertFalse(otpRes.optBoolean("ok"));

                List<TestHttpServer.RecordedRequest> reqs = server.requests().subList(before, server.requests().size())
                        .stream().filter(r -> "/pair".equals(r.path)).collect(Collectors.toList());
                assertEquals(2, reqs.size());
                for (TestHttpServer.RecordedRequest req : reqs) {
                    assertEquals("http", req.scheme);
                    assertEquals("/pair", req.path);
                    assertEquals(List.of(model), req.queryValues("devicename"));
                    assertEquals(List.of("client"), req.queryValues("uniqueid"));
                    assertEquals("1", req.queryParam("updateState"));
                    assertNotNull(req.queryParam("uuid"));
                    assertEquals("getservercert", req.queryParam("phrase"));
                    assertNotNull(req.queryParam("salt"));
                    assertNotNull(req.queryParam("clientcert"));
                }
                assertNull(reqs.get(0).queryParam("otpauth"));
                assertTrue(reqs.get(1).queryParam("otpauth").matches("[0-9A-F]{64}"));
            }
        }
    }
}
