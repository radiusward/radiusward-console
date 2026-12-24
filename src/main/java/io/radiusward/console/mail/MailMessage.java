/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.mail;

/** One mail: one recipient, a subject, a text part and an HTML part. */
public record MailMessage(String to, String subject, String text, String html) {}
