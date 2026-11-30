package com.ticketmaster.ticketmaster.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;

class OpenApiConfigTest {

    @Test
    void declaresConfiguredPublicApiServerAndBearerAuthentication() {
        var openApi = new OpenApiConfig("https://ticket-master-server-production.up.railway.app")
                .ticketMasterOpenAPI();

        assertEquals(1, openApi.getServers().size());
        assertEquals("https://ticket-master-server-production.up.railway.app",
                openApi.getServers().get(0).getUrl());
        assertNotNull(openApi.getComponents().getSecuritySchemes().get("bearerAuth"));
    }
}
