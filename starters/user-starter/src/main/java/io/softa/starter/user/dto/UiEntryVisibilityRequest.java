package io.softa.starter.user.dto;

/**
 * @param entryId the entry to show or hide
 * @param visible false to hide it from everyone in the tenant
 */
public record UiEntryVisibilityRequest(String entryId, Boolean visible) {
}
