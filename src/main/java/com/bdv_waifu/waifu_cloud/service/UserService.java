package com.bdv_waifu.waifu_cloud.service;

import com.bdv_waifu.waifu_cloud.domain.UserDomain;
import com.bdv_waifu.waifu_cloud.mapper.UserMapper;
import com.bdv_waifu.waifu_cloud.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class UserService {
	private final UserRepository users;
	private final UserMapper mapper;
	private final TransactionTemplate transactions;

	public UserService(UserRepository users, UserMapper mapper, PlatformTransactionManager manager) {
		this.users = users; this.mapper = mapper; this.transactions = new TransactionTemplate(manager);
		this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	public UserDomain resolve(UserDomain identity) {
		try {
			return transactions.execute(status -> users.findByIssuerAndSubject(identity.issuer(), identity.subject())
				.map(mapper::toDomain).orElseGet(() -> mapper.toDomain(users.saveAndFlush(mapper.toEntity(identity)))));
		} catch (DataIntegrityViolationException conflict) {
			// Concurrent first requests may insert the same identity; retry after rollback.
			return transactions.execute(status -> users.findByIssuerAndSubject(identity.issuer(), identity.subject())
				.map(mapper::toDomain).orElseThrow(() -> conflict));
		}
	}
}
