package com.dyland.jobpilot.offer;

/**
 * Where an offer stands. NEW = not applied yet; everything else means "don't apply again".
 * EXPIRED = the offer was taken down before you applied: out of the queue, but not an application.
 */
public enum ApplicationStatus {
    NEW, APPLIED, INTERVIEW, OFFER, REJECTED, WITHDRAWN, EXPIRED
}
