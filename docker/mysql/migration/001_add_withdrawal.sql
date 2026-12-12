-- 経費申請のステータスにWITHDRAWNを追加
ALTER TABLE expenses
    DROP CHECK chk_expenses_status,
    ADD CONSTRAINT chk_expenses_status
        CHECK (status IN ('DRAFT', 'PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN'));

-- 承認履歴のアクションにWITHDRAWを追加
ALTER TABLE approval_histories
    DROP CHECK chk_approval_histories_action,
    ADD CONSTRAINT chk_approval_histories_action
        CHECK (action IN ('SUBMIT', 'APPROVE', 'REJECT', 'WITHDRAW'));
