package com.renterp.domain.tenantfinance.repository;

import com.renterp.domain.tenantfinance.entity.TenantDepositEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface TenantDepositEntryRepository extends JpaRepository<TenantDepositEntry, UUID> {

    List<TenantDepositEntry> findByMembershipIdOrderByCreatedAtDesc(UUID membershipId);
}
