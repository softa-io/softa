package io.softa.starter.flow.runtime.spi;

/**
 * SPI by which an application lets someone view a record's approval who neither takes part in it nor reads the record
 * with their own permissions: a register of approved requests, say, whose readers may open the request behind each row.
 *
 * <p>Asked last, as the caller, with their permissions in force, and only about records that were submitted for approval.
 * Every implementation is asked until one says yes; without any, nobody more is let in.
 *
 * <p><b>Viewing only.</b> Whoever is let in sees the record's approval and the record as someone with no step in it
 * does: without the sensitive fields they may see on no row and without what the approval's steps hide. They do not
 * become a participant, so they may not comment, act on a task, withdraw or preview a submission, and the record's own
 * API still refuses them.
 */
@FunctionalInterface
public interface RecordApprovalViewer {

    /**
     * Whether the current caller may view the approval of this record, and the record through it.
     *
     * @param modelName the record's model
     * @param rowId     the record
     */
    boolean mayView(String modelName, String rowId);
}
