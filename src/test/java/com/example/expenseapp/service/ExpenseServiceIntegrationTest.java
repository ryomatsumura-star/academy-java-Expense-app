package com.example.expenseapp.service;

import com.example.expenseapp.audit.AuditLogService;
import com.example.expenseapp.entity.ExpenseStatus;
import com.example.expenseapp.exception.ExpenseNotFoundException;
import com.example.expenseapp.exception.InvalidExpenseStateException;
import com.example.expenseapp.exception.OptimisticLockException;
import com.example.expenseapp.security.LoginUser;
import com.example.expenseapp.service.dto.ExpenseSaveCommand;
import com.example.expenseapp.support.AbstractMySqlIntegrationTest;
import com.example.expenseapp.support.AuditLogAssertions;
import com.example.expenseapp.support.ExpenseTestDataFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;


import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExpenseServiceIntegrationTest extends AbstractMySqlIntegrationTest {

    @Autowired
    private ExpenseService expenseService;

    @Autowired
    private ReceiptStorageService receiptStorageService;

    @Autowired
    private ApprovalService approvalService;

    @Test
    void createDraftAndSubmit() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("出張交通費"));

        assertThat(created.getExpenseId()).isNotNull();
        assertThat(created.getStatus()).isEqualTo(ExpenseStatus.DRAFT);
        assertThat(created.getTotalAmount()).isEqualTo(1500);
        assertThat(created.getDetails()).hasSize(1);

        var submitted = submitWithReceipt(yamada, created);
        assertThat(submitted.getStatus()).isEqualTo(ExpenseStatus.PENDING);
        assertThat(submitted.getSubmittedAt()).isNotNull();
        assertThat(submitted.getVersion()).isEqualTo(created.getVersion() + 2);
    }

    @Test
    void createDraftRecordsAuditLog() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("監査ログテスト"));

        assertThat(AuditLogAssertions.countByAction(
                jdbcTemplate,
                AuditLogService.ACTION_EXPENSE_CREATE,
                created.getExpenseId())).isEqualTo(1);
    }

    @Test
    void updateDraftRecalculatesTotalAmount() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("更新前"));

        ExpenseSaveCommand update = ExpenseTestDataFactory.commandWithAmounts("更新後", 1000, 2500);
        update.setVersion(created.getVersion());

        var updated = expenseService.updateDraft(created.getExpenseId(), yamada, update);
        assertThat(updated.getTitle()).isEqualTo("更新後");
        assertThat(updated.getTotalAmount()).isEqualTo(3500);
        assertThat(updated.getDetails()).hasSize(2);
        assertThat(updated.getVersion()).isEqualTo(created.getVersion() + 1);
    }

    @Test
    void deleteDraftRemovesExpense() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("削除テスト"));

        expenseService.deleteDraft(created.getExpenseId(), yamada, created.getVersion());

        assertThatThrownBy(() -> expenseService.getExpenseForOwner(created.getExpenseId(), yamada))
                .isInstanceOf(ExpenseNotFoundException.class);
    }

    @Test
    void findMyExpensesFiltersByStatusAndKeyword() {
        LoginUser yamada = loginAs("yamada");
        var draft = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("ユニーク下書きキーワード"));
        var submitted = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("別件名"));
        submitWithReceipt(yamada, submitted);

        assertThat(expenseService.findMyExpenses(yamada, "ユニーク下書き", ExpenseStatus.DRAFT))
                .extracting("expenseId")
                .containsExactly(draft.getExpenseId());

        assertThat(expenseService.findMyExpenses(yamada, null, ExpenseStatus.PENDING))
                .extracting("expenseId")
                .contains(submitted.getExpenseId());
    }

    @Test
    void findMyExpensesDoesNotMatchOwnUsername() {
        LoginUser yamada = loginAs("yamada");
        expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("交通費のみ"));

        assertThat(expenseService.findMyExpenses(yamada, "yamada", null))
                .extracting("title")
                .doesNotContain("交通費のみ");
    }

    @Test
    void submitPendingExpenseFails() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("二重申請テスト"));
        var submitted = submitWithReceipt(yamada, created);

        assertThatThrownBy(() -> expenseService.submit(submitted.getExpenseId(), yamada, submitted.getVersion()))
                .isInstanceOf(InvalidExpenseStateException.class);
    }

    @Test
    void editPendingExpenseFails() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("編集不可テスト"));
        var submitted = submitWithReceipt(yamada, created);

        ExpenseSaveCommand update = ExpenseTestDataFactory.sampleCommand("更新試行");
        update.setVersion(submitted.getVersion());

        assertThatThrownBy(() -> expenseService.updateDraft(submitted.getExpenseId(), yamada, update))
                .isInstanceOf(InvalidExpenseStateException.class);
    }

    @Test
    void attachReceiptIncrementsVersion() throws Exception {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("領収書テスト"));
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "receipt.png",
                "image/png",
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});

        var updated = expenseService.attachReceipt(created.getExpenseId(), yamada, created.getVersion(), file);

        assertThat(updated.getReceiptImages()).hasSize(1);
        assertThat(updated.getReceiptImages().getFirst().getFilePath()).endsWith(".png");
        assertThat(updated.getVersion()).isEqualTo(created.getVersion() + 1);
    }

    @Test
    void deleteDraftRemovesReceiptFiles() throws Exception {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("領収書削除"));
        var updated = expenseService.attachReceipt(
                created.getExpenseId(),
                yamada,
                created.getVersion(),
                new MockMultipartFile(
                        "file",
                        "receipt.png",
                        "image/png",
                        new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}));
        Path stored = receiptStorageService.resolvePath(updated.getReceiptImages().getFirst().getFilePath());
        assertThat(stored).exists();

        expenseService.deleteDraft(updated.getExpenseId(), yamada, updated.getVersion());

        assertThat(stored).doesNotExist();
        assertThat(stored.getParent()).doesNotExist();
    }

    @Test
    void updateDraftFailsWhenVersionIsStale() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("楽観排他テスト"));

        ExpenseSaveCommand update = ExpenseTestDataFactory.sampleCommand("更新後タイトル");
        update.setVersion(999);

        assertThatThrownBy(() -> expenseService.updateDraft(created.getExpenseId(), yamada, update))
                .isInstanceOf(OptimisticLockException.class);
    }

    @Test
    void submitFailsWhenVersionIsStale() throws Exception {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("申請排他テスト"));
        var withReceipt = expenseService.attachReceipt(
                created.getExpenseId(), yamada, created.getVersion(), ExpenseTestDataFactory.pngReceipt());

        assertThatThrownBy(() -> expenseService.submit(withReceipt.getExpenseId(), yamada, 999))
                .isInstanceOf(OptimisticLockException.class);
    }

    @Test
    void cannotAccessOtherUsersExpense() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("他人の経費"));

        LoginUser takahashi = loginAs("takahashi");
        assertThatThrownBy(() -> expenseService.getExpenseForOwner(created.getExpenseId(), takahashi))
                .isInstanceOf(ExpenseNotFoundException.class);
    }

    @Test
    void submitWithoutReceiptFails() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("領収書なし申請"));

        assertThatThrownBy(() -> expenseService.submit(created.getExpenseId(), yamada, created.getVersion()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("申請するには領収書を1件以上添付してください。");
    }

    @Test
    void deleteReceiptRemovesFileAndRow() throws Exception {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("領収書個別削除"));
        var attached = expenseService.attachReceipt(
                created.getExpenseId(), yamada, created.getVersion(), ExpenseTestDataFactory.pngReceipt());
        var image = attached.getReceiptImages().getFirst();
        Path stored = receiptStorageService.resolvePath(image.getFilePath());
        assertThat(stored).exists();

        var afterDelete = expenseService.deleteReceipt(
                attached.getExpenseId(), yamada, attached.getVersion(), image.getImageId());

        assertThat(afterDelete.getReceiptImages()).isEmpty();
        assertThat(afterDelete.getVersion()).isEqualTo(attached.getVersion() + 1);
        assertThat(stored).doesNotExist();
    }

    @Test
    void withdrawPendingExpense() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("取り下げテスト"));
        var submitted = submitWithReceipt(yamada, created);

        var withdrawn = expenseService.withdraw(submitted.getExpenseId(), yamada, submitted.getVersion(), "申請内容に誤りがあったため");

        assertThat(withdrawn.getStatus()).isEqualTo(ExpenseStatus.WITHDRAWN);
    }

    @Test
    void withdrawWithoutCommentFails() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("取り下げ理由未入力テスト"));
        var submitted = submitWithReceipt(yamada, created);

        assertThatThrownBy(() -> expenseService.withdraw(submitted.getExpenseId(), yamada, submitted.getVersion(), ""))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> expenseService.withdraw(submitted.getExpenseId(), yamada, submitted.getVersion(), "   "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void cannotWithdrawOtherUsersExpense() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("他人の経費取り下げテスト"));
        var submitted = submitWithReceipt(yamada, created);

        LoginUser takahashi = loginAs("takahashi");
        assertThat(takahashi.isApprover()).isFalse();

        assertThatThrownBy(() -> expenseService.withdraw(submitted.getExpenseId(), takahashi, submitted.getVersion(), "取り下げ理由"))
                .isInstanceOf(ExpenseNotFoundException.class);
    }

    @Test
    void approverCannotWithdrawExpense() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("承認者取り下げテスト"));
        var submitted = submitWithReceipt(yamada, created);

        LoginUser sato = loginAs("sato");
        assertThat(sato.isApprover()).isTrue();

        assertThatThrownBy(() -> expenseService.withdraw(submitted.getExpenseId(), sato, submitted.getVersion(), "取り下げ理由"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void withdrawNonPendingExpenseFails() {
        LoginUser yamada = loginAs("yamada");

        // 下書き
        var draft = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("下書き取り下げテスト"));

        assertThatThrownBy(() -> expenseService.withdraw(draft.getExpenseId(), yamada, draft.getVersion(), "取り下げ理由"))
                .isInstanceOf(InvalidExpenseStateException.class);

        // 差戻し済み
        var rejectedDraft = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("差戻し済み取り下げテスト"));
        var rejectedSubmitted = submitWithReceipt(yamada, rejectedDraft);

        LoginUser sato = loginAs("sato");
        var rejected = approvalService.reject(rejectedSubmitted.getExpenseId(), sato, rejectedSubmitted.getVersion(), "差戻し理由");

        loginAs("yamada");

        assertThat(rejected.getStatus()).isEqualTo(ExpenseStatus.REJECTED);
        assertThatThrownBy(() -> expenseService.withdraw(rejected.getExpenseId(), yamada, rejected.getVersion(), "取り下げ理由"))
                .isInstanceOf(InvalidExpenseStateException.class);

        // 承認済み
        var approvedDraft = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("承認済み取り下げテスト"));
        var approvedSubmitted = submitWithReceipt(yamada, approvedDraft);

        sato = loginAs("sato");
        var firstApproved = approvalService.approve(approvedSubmitted.getExpenseId(), sato, approvedSubmitted.getVersion(), "一次承認");

        LoginUser suzuki = loginAs("suzuki");
        var approved = approvalService.approve(firstApproved.getExpenseId(), suzuki, firstApproved.getVersion(), "最終承認");

        loginAs("yamada");

        assertThat(approved.getStatus()).isEqualTo(ExpenseStatus.APPROVED);
        assertThatThrownBy(() -> expenseService.withdraw(approved.getExpenseId(), yamada, approved.getVersion(), "取り下げ理由"))
                .isInstanceOf(InvalidExpenseStateException.class);

        // 取り下げ済み
        var withdrawnDraft = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("再取り下げテスト"));
        var withdrawnSubmitted = submitWithReceipt(yamada, withdrawnDraft);
        var withdrawn = expenseService.withdraw(withdrawnSubmitted.getExpenseId(), yamada, withdrawnSubmitted.getVersion(), "取り下げ理由");

        assertThat(withdrawn.getStatus()).isEqualTo(ExpenseStatus.WITHDRAWN);
        assertThatThrownBy(() -> expenseService.withdraw(withdrawn.getExpenseId(), yamada, withdrawn.getVersion(), "再取り下げ理由"))
                .isInstanceOf(InvalidExpenseStateException.class);
    }

    @Test
    void cannotModifyWithdrawnExpense() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("取り下げ後の操作テスト"));
        var submitted = submitWithReceipt(yamada, created);
        var withdrawn = expenseService.withdraw(submitted.getExpenseId(), yamada, submitted.getVersion(), "取り下げ理由");

        // 編集
        ExpenseSaveCommand update = ExpenseTestDataFactory.sampleCommand("更新試行");
        update.setVersion(withdrawn.getVersion());

        assertThatThrownBy(() -> expenseService.updateDraft(withdrawn.getExpenseId(), yamada, update))
                .isInstanceOf(InvalidExpenseStateException.class);

        // 削除
        assertThatThrownBy(() -> expenseService.deleteDraft(withdrawn.getExpenseId(), yamada, withdrawn.getVersion()))
                .isInstanceOf(InvalidExpenseStateException.class);

        // 再申請
        assertThatThrownBy(() -> expenseService.submit(withdrawn.getExpenseId(), yamada, withdrawn.getVersion()))
                .isInstanceOf(InvalidExpenseStateException.class);
    }

    @Test
    void withdrawRecordsApprovalHistory() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("取り下げ履歴テスト"));
        var submitted = submitWithReceipt(yamada, created);

        String comment = "申請内容に誤りがあったため";

        expenseService.withdraw(submitted.getExpenseId(), yamada, submitted.getVersion(), comment);

        var histories = jdbcTemplate.queryForList(
                "SELECT approver_user_id, comment FROM approval_histories WHERE expense_id = ? AND action = 'WITHDRAW'",
                submitted.getExpenseId());

        assertThat(histories).hasSize(1);
        assertThat(histories.getFirst())
                .containsEntry("approver_user_id", yamada.getUserId())
                .containsEntry("comment", comment);
    }

    @Test
    void withdrawFailsWhenVersionIsStale() {
        LoginUser yamada = loginAs("yamada");
        var created = expenseService.createDraft(yamada, ExpenseTestDataFactory.sampleCommand("取り下げ排他テスト"));
        var submitted = submitWithReceipt(yamada, created);

        assertThatThrownBy(() -> expenseService.withdraw(submitted.getExpenseId(), yamada, submitted.getVersion() - 1, "取り下げ理由"))
                .isInstanceOf(OptimisticLockException.class);
    }



}
