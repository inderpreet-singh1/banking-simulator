package com.example.bank.dao;

import com.example.bank.model.AccountStatus;
import com.example.bank.model.AccountMetric;
import com.example.bank.model.AccountType;
import com.example.bank.model.BankAccount;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

public interface AccountRepository {
    long insert(Connection connection, String owner, AccountType type, BigDecimal balance) throws SQLException;
    BankAccount find(Connection connection, long accountNumber, boolean lock) throws SQLException;
    List<BankAccount> list(Connection connection, String ownerOrNull) throws SQLException;
    boolean userExists(Connection connection, String username) throws SQLException;
    boolean owns(Connection connection, Long accountNumber, String username) throws SQLException;
    void updateBalance(Connection connection, long accountNumber, BigDecimal balance) throws SQLException;
    void updateStatus(Connection connection, long accountNumber, AccountStatus status) throws SQLException;
    default List<AccountMetric> metrics(Connection connection, String ownerOrNull) throws SQLException { return List.of(); }
}
