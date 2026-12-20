package com.dyland.jobpilot.ingest.parser;

import com.dyland.jobpilot.ingest.OfferSource;
import org.springframework.stereotype.Component;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Computrabajo (Peru) alert emails from trabajos_pe@computrabajo.com (20/12/2026).
 *
 * <p>Only "Tu lista de empleos" emails ("Últimas 7 ofertas publicadas de Analista programador en Lima") list
 * offers. Cards: title, an optional company rating ("4.1"), company, "District, Province" ("San Isidro, Lima"),
 * optional salary ("S/. 2.000,00 (Mensual)"), age ("Hace 2 días"). Job links are tracking links
 * {@code go.computrabajo.com/go/app/o_detail?url=<encoded offer url>}. The many "Empresas buscan talento joven"
 * teaser emails only link to a search page and give 0 offers.
 */
@Component
public class ComputrabajoAlertParser extends LinkCardAlertParser {

    private static final Pattern JOB_LINK = Pattern.compile(
            "computrabajo\\.com/ofertas-de-trabajo/oferta-de-trabajo-", Pattern.CASE_INSENSITIVE);

    /** The offer id at the end of the slug: "...-en-san-isidro-63538829257B416561373E686DCF3405". */
    private static final Pattern JOB_ID = Pattern.compile("oferta-de-trabajo-[a-z0-9-]*?-([0-9A-F]{16,})(?:[?#]|$)");

    /** "San Isidro, Lima", "Ventanilla, Callao": one comma, two place names. */
    private static final Pattern DISTRICT_PROVINCE = Pattern.compile("^[\\p{L} .'-]{2,40}, [\\p{L} .'-]{2,40}$");

    @Override
    public OfferSource source() {
        return OfferSource.COMPUTRABAJO;
    }

    @Override
    protected Pattern jobLinkPattern() {
        return JOB_LINK;
    }

    @Override
    protected Pattern jobIdPattern() {
        return JOB_ID;
    }

    @Override
    protected List<String> senderMarkers() {
        return List.of("computrabajo");
    }

    @Override
    protected boolean isJobLink(String href) {
        return realUrl(href).map(u -> JOB_LINK.matcher(u).find()).orElse(false);
    }

    @Override
    protected String jobKey(String href) {
        return realUrl(href).map(u -> {
            Matcher m = JOB_ID.matcher(u);
            return m.find() ? "computrabajo-" + m.group(1) : u;
        }).orElse(href);
    }

    /** Clean offer URL: the decoded target without tracking parameters. */
    @Override
    protected String offerUrl(String href) {
        return realUrl(href).map(u -> u.replaceAll("[?#].*$", "")).orElse(href);
    }

    @Override
    protected Optional<String> pickLocation(List<String> rest) {
        // A company can contain "PERU" ("ASESORIA DE SERVICIOS PERU TOTAL CONFIANZA"): take the "District, Province"
        // line first.
        return rest.stream().filter(l -> DISTRICT_PROVINCE.matcher(l).matches()).findFirst()
                .or(() -> super.pickLocation(rest));
    }

    /** The company rating sits on the same line as the name: "4.1 Textiles Camones" -> "Textiles Camones". */
    @Override
    protected String cleanCompany(String company) {
        String c = company.replaceFirst("^\\d[.,]\\d\\s+", "").trim();
        return c.isEmpty() ? company : c;
    }

    /** Plain offer link, or the one inside go.computrabajo.com/...?url=... */
    static Optional<String> realUrl(String href) {
        if (href == null) {
            return Optional.empty();
        }
        String h = href.trim();
        int i = h.toLowerCase(Locale.ROOT).indexOf("url=");
        if (h.contains("go.computrabajo.com") && i >= 0) {
            String encoded = h.substring(i + 4);
            int amp = encoded.indexOf('&');
            if (amp >= 0) {
                encoded = encoded.substring(0, amp);
            }
            try {
                return Optional.of(URLDecoder.decode(encoded, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
        return h.contains("computrabajo.com") ? Optional.of(h) : Optional.empty();
    }
}
