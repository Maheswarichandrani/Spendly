package com.sm.spendly.common.web;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One page of a long list. To get the next page, send {@code nextCursor} back as
 * {@code ?cursor=}. {@code null} means this was the last page.
 *
 * <p>The cursor is opaque to the app: it must not parse or build one.
 */
public record CursorPage<T>(
		List<T> items,
		@Schema(description = "Pass as ?cursor= for the next page. null = no more items.", nullable = true)
		String nextCursor) {
}
