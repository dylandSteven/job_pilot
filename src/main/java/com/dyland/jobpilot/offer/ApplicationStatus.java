package com.dyland.jobpilot.offer;

/** Where an offer stands. NEW = not applied yet; everything else means "don't apply again". */
public enum ApplicationStatus {
    NEW, APPLIED, INTERVIEW, OFFER, REJECTED, WITHDRAWN
}
