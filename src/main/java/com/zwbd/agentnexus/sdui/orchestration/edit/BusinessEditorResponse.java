package com.zwbd.agentnexus.sdui.orchestration.edit;

import com.zwbd.agentnexus.sdui.orchestration.validate.BusinessConfigChecker;

/** Typed HTTP projection for an editor mutation. */
public sealed interface BusinessEditorResponse
        permits BusinessEditorResponse.Saved, BusinessEditorResponse.Rejected {

    record Saved(boolean ok, String businessId, int version,
                 BusinessConfigChecker.ValidationProjection validation) implements BusinessEditorResponse {
        public Saved(String businessId, int version, BusinessConfigChecker.ValidationProjection validation) {
            this(true, businessId, version, validation);
        }

        public Saved {
            if (!ok) {
                throw new IllegalArgumentException("saved response must be successful");
            }
        }
    }

    record Rejected(boolean ok, String error) implements BusinessEditorResponse {
        public Rejected(String error) {
            this(false, error);
        }

        public Rejected {
            if (ok) {
                throw new IllegalArgumentException("rejected response must be unsuccessful");
            }
        }
    }
}
