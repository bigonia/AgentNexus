package com.zwbd.agentnexus.sdui.dto;

/** Request for inserting and wiring an explicit value-conversion step. */
public record InsertConverterRequest(String converter, String sourceReference,
                                     String targetKind, String targetName) {
}
