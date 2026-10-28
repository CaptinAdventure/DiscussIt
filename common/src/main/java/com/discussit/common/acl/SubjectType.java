package com.discussit.common.acl;

/**
 * Who an ACL entry applies to.
 */
public enum SubjectType {
    /** Every member of the guild ({@code subjectId} is ignored and stored as 0). */
    EVERYONE,
    /** A single user identified by {@code subjectId}. */
    USER
}
