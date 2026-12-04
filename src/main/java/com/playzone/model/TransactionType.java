package com.playzone.model;

/** 잔액이 변한 거래의 종류. DB의 wallet_transactions.transaction_type 값과 같다. */
public enum TransactionType {

    /** 지급 (잔액 증가) */
    EARN,

    /** 차감 (잔액 감소) */
    SPEND
}
