package io.softa.starter.flow.runtime.spi;

/**
 * SPI by which an application lets someone view a record's approval who neither takes part in it nor reads the record
 * with their own permissions: a register of approved requests, say, whose readers may open the request behind each row.
 *
 * <p>Asked last, as the caller, with their permissions in force. Every implementation is asked until one says yes;
 * without any, nobody more is let in. A record that has no approval here is asked about too — one decided before its
 * model was approved by flows has none — so an implementation says yes only to what its register shows, never to a
 * draft.
 *
 * <p><b>Viewing only.</b> Whoever is let in sees the record's approval and the record as a participant without a step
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
