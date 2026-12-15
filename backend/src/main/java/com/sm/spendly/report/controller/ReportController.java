package com.sm.spendly.report.controller;

import java.time.LocalDate;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.sm.spendly.common.security.CurrentUser;
import com.sm.spendly.common.web.ApiProblem;
import com.sm.spendly.report.dto.PeriodType;
import com.sm.spendly.report.dto.SummaryResponse;
import com.sm.spendly.report.service.ReportService;

@RestController
@RequestMapping("/api/v1/reports")
@Tag(name = "Reports", description = "Totals, comparisons and chart data. Only income and expense count.")
public class ReportController {

	private final ReportService reportService;

	private final CurrentUser currentUser;

	public ReportController(ReportService reportService, CurrentUser currentUser) {
		this.reportService = reportService;
		this.currentUser = currentUser;
	}

	@GetMapping("/summary")
	@Operation(summary = "Dashboard summary for a period",
			description = "Income, expense and net, the previous period and % change, spending and income by "
					+ "category, a daily or monthly trend, and the 5 newest transactions. Days are in my timezone; "
					+ "the week starts on my weekStart. Transfers never count.")
	@ApiResponse(responseCode = "200", description = "The summary")
	@ApiResponse(responseCode = "400", description = "`INVALID_PERIOD`, `INVALID_PARAMETER`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public SummaryResponse summary(
			@RequestParam(defaultValue = "THIS_MONTH") PeriodType period,
			@Parameter(description = "CUSTOM only: first day, inclusive.", example = "2026-12-01")
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@Parameter(description = "CUSTOM only: last day, inclusive.", example = "2026-12-15")
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
		return reportService.summary(currentUser.id(), period, from, to);
	}

}
