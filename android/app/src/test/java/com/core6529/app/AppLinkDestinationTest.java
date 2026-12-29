package com.core6529.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class AppLinkDestinationTest {

    private static String navigate(String path) {
        return AppLinkDestination.resolve(AppLinkDestination.SCHEME + "://navigate" + path);
    }

    @Test
    public void routesTheWebsiteKeepsOutOfTheAppAreLeftToTheWebsite() {
        // MOBILE_APP_EXCLUDED_ROUTES in the website's helpers/mobileAppLinks.ts.
        String[] routes = {
            "/open-mobile",
            "/access",
            "/restricted",
            "/accept-connection-sharing",
            "/app-wallets",
            "/tools/app-wallets",
            "/auth",
            "/api",
            "/tools/api",
        };
        for (String route : routes) {
            assertNull(route, navigate(route));
            assertNull(route, navigate(route + "/page"));
            assertNull(route, navigate(route + "?a=1#b"));
        }
        assertNull(navigate("/tools/%61pi"));
    }

    @Test
    public void routesThatOnlyStartLikeAnExcludedRouteOpen() {
        assertEquals("/tools", navigate("/tools"));
        assertEquals("/tools/api-example", navigate("/tools/api-example"));
        assertEquals("/messages?wave=1#top", navigate("/messages?wave=1#top"));
    }
}
