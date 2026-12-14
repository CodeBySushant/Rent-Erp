package com.renterp.domain.tenancy.service;

import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.common.exception.DuplicateResourceException;
import com.renterp.common.exception.InvalidOperationException;
import com.renterp.common.exception.ResourceNotFoundException;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.tenancy.dto.CreateJoinRequestRequest;
import com.renterp.domain.tenancy.dto.JoinRequestDecisionRequest;
import com.renterp.domain.tenancy.dto.JoinRequestResponse;
import com.renterp.domain.tenancy.dto.MembershipResponse;
import com.renterp.domain.tenancy.entity.JoinRequest;
import com.renterp.domain.tenancy.entity.JoinRequest.JoinRequestStatus;
import com.renterp.domain.tenancy.entity.TenantProfile;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.repository.JoinRequestRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class JoinRequestService {

    private static final Logger log = LogManager.getLogger(JoinRequestService.class);

    // H12: how long a join request waits for the owner. Spec §14.3 T1 said 5
    // minutes; H12 made it 7 days. Since 13 Nov 2026 it is 24 hours (owner):
    // an unanswered request lapses and the tenant is free to ask elsewhere.
    // Configurable (app.tenancy.join-request-ttl-hours).
    private final Duration requestTtl;

    private final NotificationService notifier;
    private final JoinRequestRepository joinRepository;
    private final TenantProfileRepository profileRepository;
    private final PropertyRepository propertyRepository;
    private final BlockedTenantService blockedService;
    private final MembershipService membershipService;
    private final List<Integer> cooldownSteps;

    public JoinRequestService(JoinRequestRepository joinRepository,
                               TenantProfileRepository profileRepository,
                               PropertyRepository propertyRepository,
                               BlockedTenantService blockedService,
                               MembershipService membershipService, NotificationService notifier,
                               @org.springframework.beans.factory.annotation.Value(
                                       "${app.tenancy.join-request-ttl-hours:24}") long ttlHours,
                               @org.springframework.beans.factory.annotation.Value(
                                       "${app.tenancy.join-reject-cooldown-minutes:30,120,480}")
                               String cooldownMinutes) {
        this.requestTtl = Duration.ofHours(Math.max(1, ttlHours));
        this.cooldownSteps = parseSteps(cooldownMinutes);
        this.joinRepository = joinRepository;
        this.profileRepository = profileRepository;
        this.propertyRepository = propertyRepository;
        this.blockedService = blockedService;
        this.membershipService = membershipService;
        this.notifier = notifier;
    }

    @Transactional
    public JoinRequestResponse create(CreateJoinRequestRequest req) {
        TenantProfile tenant = profileRepository.findById(req.getTenantProfileId())
                .orElseThrow(() -> new ResourceNotFoundException("TenantProfile", "id", req.getTenantProfileId()));
        // Only linked tenants (with a users row) may create join requests — unlinked
        // tenants are onboarded directly by the landlord via POST /memberships (T7).
        if (tenant.getUserId() == null) {
            throw new InvalidOperationException(
                    "Only linked tenants may create join requests — unlinked tenants are onboarded by the landlord directly");
        }
        if (!propertyRepository.existsById(req.getPropertyId())) {
            throw new ResourceNotFoundException("Property", "id", req.getPropertyId());
        }
        // M8: a closed property takes no join requests.
        propertyRepository.findById(req.getPropertyId()).filter(p -> !p.isActive()).ifPresent(p -> {
            throw com.renterp.common.exception.ApiException.conflict("PROPERTY_INACTIVE",
                    "This property is no longer taking tenants.");
        });

        // T3 — property has blocked this tenant. Neutral message per spec, but still 409.
        if (blockedService.isBlocked(req.getPropertyId(), req.getTenantProfileId())) {
            throw new InvalidOperationException(
                    "This landlord is not accepting new join requests from you at this time");
        }

        // Batch 36: after a rejection the tenant waits before asking the same
        // property again: 30 min, then 2 h, then 8 h (counted since the last
        // acceptance there, within 30 days). Other properties are not affected.
        cooldownLeft(req.getTenantProfileId(), req.getPropertyId(), Instant.now()).ifPresent(left -> {
            throw com.renterp.common.exception.ApiException.tooManyRequests("JOIN_COOLDOWN",
                    "The owner declined your last request. You can ask again in " + waitText(left) + ".");
        });

        // T4 — one PENDING per (tenant, property). Expire any stale PENDING first.
        joinRepository.findByTenantProfileIdAndPropertyIdAndStatus(
                req.getTenantProfileId(), req.getPropertyId(), JoinRequestStatus.PENDING)
                .ifPresent(existing -> {
                    if (expireIfStale(existing) == JoinRequestStatus.PENDING) {
                        throw new DuplicateResourceException("JoinRequest",
                                "tenantProfileId+propertyId (pending)", req.getTenantProfileId() + "+" + req.getPropertyId());
                    }
                });

        // One request at a time (owner, 13 Nov): a tenant waiting on another
        // property must withdraw that request (or be rejected, or let it
        // expire) before asking here.
        pendingElsewhere(req.getTenantProfileId(), req.getPropertyId()).ifPresent(other -> {
            String name = propertyRepository.findById(other.getPropertyId())
                    .map(com.renterp.domain.property.entity.Property::getName).orElse("another property");
            throw com.renterp.common.exception.ApiException.conflict("REQUEST_PENDING_ELSEWHERE",
                    "You already asked to join " + name + ". Withdraw that request first.");
        });

        Instant now = Instant.now();
        JoinRequest jr = JoinRequest.builder()
                .tenantProfileId(req.getTenantProfileId())
                .propertyId(req.getPropertyId())
                .status(JoinRequestStatus.PENDING)
                .message(req.getMessage())
                .requestedAt(now)
                .expiresAt(now.plus(requestTtl))
                .build();
        log.info("Join request created — tenant: {}, property: {}", req.getTenantProfileId(), req.getPropertyId());
        JoinRequest saved = joinRepository.saveAndFlush(jr);
        notifier.toPropertyStaff(saved.getPropertyId(), Notification.Type.JOIN_REQUESTED,
                tenant.getFullName() + " · " + tenant.getPhone(), "JOIN_REQUEST", saved.getId());
        return JoinRequestResponse.from(saved, requestTtl);
    }

    @Transactional
    public JoinRequestResponse getById(UUID id) {
        JoinRequest jr = require(id);
        expireIfStale(jr);
        return JoinRequestResponse.from(jr, requestTtl);
    }

    @Transactional
    public Page<JoinRequestResponse> list(UUID propertyId, UUID tenantProfileId, JoinRequestStatus status, Pageable pageable) {
        Page<JoinRequest> page;
        if (propertyId != null && status != null) {
            page = joinRepository.findByPropertyIdAndStatus(propertyId, status, pageable);
        } else if (propertyId != null) {
            page = joinRepository.findByPropertyId(propertyId, pageable);
        } else if (tenantProfileId != null) {
            page = joinRepository.findByTenantProfileId(tenantProfileId, pageable);
        } else {
            page = joinRepository.findAll(pageable);
        }
        // Lazy-expire — a batch sweep via db-scheduler is noted as a small follow-up.
        page.getContent().forEach(this::expireIfStale);
        return page.map(r -> JoinRequestResponse.from(r, requestTtl));
    }

    // Landlord accept — creates a membership atomically. startedAtBs required.
    @Transactional
    public MembershipResponse accept(UUID id, JoinRequestDecisionRequest req) {
        JoinRequest jr = require(id);
        if (expireIfStale(jr) != JoinRequestStatus.PENDING) {
            throw new InvalidOperationException(
                    "Join request is " + jr.getStatus() + " and cannot be accepted");
        }
        if (req.getStartedAtBs() == null || req.getStartedAtBs().isBlank()) {
            throw new InvalidOperationException("startedAtBs is required to accept a join request");
        }
        TenantPropertyMembership m = membershipService.createInternal(
                jr.getTenantProfileId(), jr.getPropertyId(), req.getStartedAtBs(), null, jr.getId());

        jr.setStatus(JoinRequestStatus.ACCEPTED);
        jr.setRespondedAt(Instant.now());
        jr.setResponseMessage(req.getResponseMessage());
        joinRepository.saveAndFlush(jr);
        log.info("Join request accepted — id: {}, membership: {}", id, m.getId());
        notifier.toProfile(jr.getTenantProfileId(), jr.getPropertyId(), Notification.Type.JOIN_ACCEPTED,
                propertyName(jr.getPropertyId()) + " · from " + req.getStartedAtBs(), "MEMBERSHIP", m.getId());
        return MembershipResponse.from(m);
    }

    /** What Add Tenant needs from a join request it is approving. */
    public record Claim(JoinRequest request, UUID tenantProfileId, String phone) {
    }

    /**
     * Add Tenant approving a join request (owner, 30 Nov): lock the request,
     * check it is for this property and still waiting, and return the
     * tenant's own profile so the tenancy goes on their account (no second
     * profile). Two owners approving at once: the second waits on the lock and
     * then finds it already accepted.
     */
    @Transactional
    public Claim claimForOnboarding(UUID joinRequestId, UUID propertyId) {
        JoinRequest jr = joinRepository.findByIdForUpdate(joinRequestId)
                .orElseThrow(() -> com.renterp.common.exception.ApiException.notFound(
                        "JOIN_REQUEST_NOT_FOUND", "This join request no longer exists."));
        if (!jr.getPropertyId().equals(propertyId)) {
            throw com.renterp.common.exception.ApiException.badRequest("JOIN_REQUEST_OTHER_PROPERTY",
                    "This join request is for a different property.");
        }
        if (expireIfStale(jr) != JoinRequestStatus.PENDING) {
            throw com.renterp.common.exception.ApiException.conflict("JOIN_REQUEST_CLOSED",
                    "This request is already " + jr.getStatus().name().toLowerCase() + ".");
        }
        TenantProfile tenant = profileRepository.findById(jr.getTenantProfileId())
                .orElseThrow(() -> new ResourceNotFoundException("TenantProfile", "id", jr.getTenantProfileId()));
        return new Claim(jr, tenant.getId(), tenant.getPhone());
    }

    /** Add Tenant saved the tenancy: the request is accepted and the tenant told. */
    @Transactional
    public void completeAccepted(JoinRequest jr, UUID membershipId, String startedAtBs) {
        jr.setStatus(JoinRequestStatus.ACCEPTED);
        jr.setRespondedAt(Instant.now());
        joinRepository.saveAndFlush(jr);
        log.info("Join request accepted via Add Tenant — id: {}, membership: {}", jr.getId(), membershipId);
        notifier.toProfile(jr.getTenantProfileId(), jr.getPropertyId(), Notification.Type.JOIN_ACCEPTED,
                propertyName(jr.getPropertyId()) + " · from " + startedAtBs, "MEMBERSHIP", membershipId);
    }

    @Transactional
    public JoinRequestResponse reject(UUID id, JoinRequestDecisionRequest req) {
        JoinRequest jr = require(id);
        if (expireIfStale(jr) != JoinRequestStatus.PENDING) {
            throw new InvalidOperationException("Join request is " + jr.getStatus() + " and cannot be rejected");
        }
        jr.setStatus(JoinRequestStatus.REJECTED);
        jr.setRespondedAt(Instant.now());
        jr.setResponseMessage(req.getResponseMessage());
        notifier.toProfile(jr.getTenantProfileId(), jr.getPropertyId(), Notification.Type.JOIN_REJECTED,
                propertyName(jr.getPropertyId())
                        + (req.getResponseMessage() == null ? "" : " · " + req.getResponseMessage()),
                "JOIN_REQUEST", jr.getId());
        return JoinRequestResponse.from(joinRepository.saveAndFlush(jr), requestTtl);
    }

    /** Batch 36: how long the tenant must still wait after rejections here, if at all. */
    java.util.Optional<Duration> cooldownLeft(UUID tenantProfileId, UUID propertyId, Instant now) {
        List<JoinRequest> decided = joinRepository
                .findByTenantProfileIdAndPropertyIdAndStatusInAndRespondedAtAfterOrderByRespondedAtDesc(
                        tenantProfileId, propertyId,
                        List.of(JoinRequestStatus.REJECTED, JoinRequestStatus.ACCEPTED),
                        now.minus(Duration.ofDays(30)));
        int rejections = 0;
        for (JoinRequest j : decided) {
            if (j.getStatus() == JoinRequestStatus.ACCEPTED) {
                break;
            }
            rejections++;
        }
        if (rejections == 0) {
            return java.util.Optional.empty();
        }
        int minutes = cooldownSteps.get(Math.min(rejections, cooldownSteps.size()) - 1);
        Instant until = decided.get(0).getRespondedAt().plus(Duration.ofMinutes(minutes));
        return until.isAfter(now) ? java.util.Optional.of(Duration.between(now, until)) : java.util.Optional.empty();
    }

    /** "30,120,480" -> [30, 120, 480]; anything unreadable falls back to those. */
    static List<Integer> parseSteps(String text) {
        try {
            List<Integer> steps = java.util.Arrays.stream(text.split(","))
                    .map(String::trim).filter(x -> !x.isEmpty()).map(Integer::parseInt)
                    .filter(x -> x > 0).toList();
            return steps.isEmpty() ? List.of(30, 120, 480) : steps;
        } catch (RuntimeException e) {
            return List.of(30, 120, 480);
        }
    }

    /** "1 h 45 min", "25 min", "1 min". */
    static String waitText(Duration left) {
        long mins = Math.max(1, (left.getSeconds() + 59) / 60);
        long h = mins / 60;
        long m = mins % 60;
        if (h == 0) {
            return m + " min";
        }
        return m == 0 ? h + " h" : h + " h " + m + " min";
    }

    private String propertyName(UUID propertyId) {
        return propertyRepository.findById(propertyId).map(p -> p.getName()).orElse("");
    }

    @Transactional
    public JoinRequestResponse cancel(UUID id) {
        JoinRequest jr = require(id);
        if (expireIfStale(jr) != JoinRequestStatus.PENDING) {
            throw new InvalidOperationException("Join request is " + jr.getStatus() + " and cannot be cancelled");
        }
        jr.setStatus(JoinRequestStatus.CANCELLED);
        jr.setRespondedAt(Instant.now());
        return JoinRequestResponse.from(joinRepository.saveAndFlush(jr), requestTtl);
    }

    /**
     * The tenant's request that is still waiting at a property other than
     * [exceptPropertyId], if any (past-expiry ones do not count).
     */
    @Transactional(readOnly = true)
    public java.util.Optional<JoinRequest> pendingElsewhere(UUID tenantProfileId, UUID exceptPropertyId) {
        Instant now = Instant.now();
        return joinRepository.findByTenantProfileId(tenantProfileId, org.springframework.data.domain.Pageable.unpaged())
                .getContent().stream()
                .filter(j -> j.getStatus() == JoinRequestStatus.PENDING && !j.isStale(requestTtl, now))
                .filter(j -> !j.getPropertyId().equals(exceptPropertyId))
                .findFirst();
    }

    /** The join-request lifetime (for /me/stay, which reports the same expiry). */
    public Duration requestTtl() {
        return requestTtl;
    }

    /**
     * Every 10 minutes: PENDING requests past their expiry become EXPIRED, so
     * owner and tenant lists show "Expired" about when the 24 hours run out,
     * not only when someone opens the request or the nightly housekeeping
     * runs. Idempotent.
     */
    @org.springframework.scheduling.annotation.Scheduled(
            fixedDelayString = "${app.tenancy.join-request-sweep-ms:600000}", initialDelay = 60_000)
    @Transactional
    public int expireStale() {
        Instant now = Instant.now();
        int n = joinRepository.expirePending(JoinRequestStatus.PENDING, JoinRequestStatus.EXPIRED,
                now, now.minus(requestTtl));
        if (n > 0) {
            log.info("Join requests expired: {}", n);
        }
        return n;
    }

    // Returns the request's effective status after applying lazy expiry.
    private JoinRequestStatus expireIfStale(JoinRequest jr) {
        if (jr.isStale(requestTtl, Instant.now())) {
            jr.setStatus(JoinRequestStatus.EXPIRED);
            joinRepository.saveAndFlush(jr);
        }
        return jr.getStatus();
    }

    private JoinRequest require(UUID id) {
        return joinRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("JoinRequest", "id", id));
    }
}
