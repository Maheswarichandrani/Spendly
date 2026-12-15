package com.sm.spendly.transaction.mapper;

import java.util.List;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import com.sm.spendly.common.money.Money;
import com.sm.spendly.transaction.dto.TransactionResponse;
import com.sm.spendly.transaction.entity.Transaction;

/**
 * Generated at compile time like CategoryMapper (note 010). One custom rule: the amount
 * goes through Money.forDisplay, so the database's 250.0000 reaches the app as "250.00".
 */
@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR,
		imports = Money.class)
public interface TransactionMapper {

	@Mapping(target = "amount", expression = "java(Money.forDisplay(transaction.getAmount()))")
	TransactionResponse toResponse(Transaction transaction);

	List<TransactionResponse> toResponses(List<Transaction> transactions);

}
