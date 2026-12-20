package com.dyland.jobpilot.apply;

import com.microsoft.playwright.Page;

import java.util.function.Predicate;

/**
 * A form filled by a filler, open in its own tab, waiting for YOUR click on the submit button.
 * sent: how to recognise this site's confirmation page. onSent: what to mark (offer APPLIED, letter SENT).
 */
public record ReadyForm(Long offerId, String site, Page page, Predicate<Page> sent, Runnable onSent) {
}
