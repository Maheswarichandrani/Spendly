package com.sm.spendly.fund.entity;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.sm.spendly.common.persistence.ClientIdEntity;

import lombok.Getter;

/**
 * A person who gives to one fund, known by phone. The fund is a plain UUID column, not a
 * {@code @ManyToOne}: nothing to lazy-load, no N+1 (same choice as Transaction).
 */
@Entity
@Table(name = "fund_contributors")
@Getter
public class FundContributor extends ClientIdEntity {

	@Column(name = "user_id", nullable = false, updatable = false)
	private UUID userId;

	@Column(name = "fund_id", nullable = false, updatable = false)
	private UUID fundId;

	// Fixed: the phone is who the person is. A different phone is a different contributor.
	@Column(name = "phone", nullable = false, updatable = false)
	private String phone;

	@Column(name = "name")
	private String name;

	protected FundContributor() {
	}

	public FundContributor(UUID id, UUID userId, UUID fundId, String phone, String name) {
		super(id);
		this.userId = userId;
		this.fundId = fundId;
		this.phone = phone;
		this.name = name;
	}

	public void rename(String name) {
		this.name = name;
	}

}
