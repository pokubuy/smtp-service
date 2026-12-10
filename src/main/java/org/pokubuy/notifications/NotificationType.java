package org.pokubuy.notifications;

enum NotificationType {
    ACCOUNT_CREATED("Добро пожаловать в Pokubuy", "Ваш аккаунт Pokubuy создан."),
    ACCOUNT_REGISTERED("Подтвердите аккаунт", "Откройте ссылку, чтобы подтвердить аккаунт. Ссылка действует 24 часа и используется один раз."),
    ACCOUNT_CONFIRMED("Аккаунт подтверждён", "Ваш аккаунт Pokubuy подтверждён."),
    PASSWORD_RESET("Восстановление пароля", "Откройте ссылку, чтобы восстановить пароль. Если вы не запрашивали восстановление, проигнорируйте это письмо."),
    ORDER_PAID("Заказ оплачен", "Оплата заказа получена."),
    ORDER_MESSAGE("Новое сообщение по заказу", "Откройте чат заказа, чтобы прочитать сообщение."),
    ORDER_FULFILLED("Заказ выполнен", "Продавец отметил заказ как выполненный."),
    ORDER_CONFIRMED("Выполнение заказа подтверждено", "Покупатель подтвердил получение услуги."),
    ORDER_CANCELLED("Заказ отменён", "Заказ отменён."),
    ORDER_DISPUTED("Открыт спор по заказу", "По заказу открыт спор."),
    ORDER_REFUNDED("Возврат по заказу", "По заказу оформлен возврат."),
    ORDER_STATUS_CHANGED("Изменился статус заказа", "Статус заказа обновлён."),
    SUPPORT_MESSAGE("Новое сообщение в поддержке", "Откройте обращение, чтобы прочитать сообщение."),
    SUPPORT_STATUS_CHANGED("Изменился статус обращения", "Статус обращения обновлён."),
    WALLET_CREDITED("Зачисление средств", "На электронный счёт зачислены средства."),
    WALLET_WITHDRAWN("Вывод средств", "Со счёта выполнен вывод средств."),
    WALLET_REFUNDED("Возврат средств", "По операции оформлен возврат."),
    LISTING_MODERATED("Решение по модерации услуги", "Модерация услуги завершена."),
    BACKEND_MAIL("", "");

    final String subject;
    final String description;

    NotificationType(String subject, String description) {
        this.subject = subject;
        this.description = description;
    }

    boolean hasAccountLink() {
        return this == ACCOUNT_REGISTERED || this == PASSWORD_RESET;
    }
}
