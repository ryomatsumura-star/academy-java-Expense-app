package com.example.expenseapp.security;

import com.example.expenseapp.entity.Expense;
import com.example.expenseapp.mapper.ApprovalRouteMapper;
import com.example.expenseapp.mapper.ExpenseMapper;
import com.example.expenseapp.mapper.ApprovalHistoryMapper;
import org.springframework.stereotype.Component;

/**
 * 経費データへの IDOR 対策用。Controller / Service から SpEL で参照する。
 * <pre>
 * {@code @PreAuthorize("@expenseAuthorizationService.isOwner(#expenseId, authentication.principal)")}
 * </pre>
 */
@Component("expenseAuthorizationService")
public class ExpenseAuthorizationService {

    private final ExpenseMapper expenseMapper;
    private final ApprovalRouteMapper approvalRouteMapper;
    private final ApprovalHistoryMapper approvalHistoryMapper;

    public ExpenseAuthorizationService(
            ExpenseMapper expenseMapper,
            ApprovalRouteMapper approvalRouteMapper,
            ApprovalHistoryMapper approvalHistoryMapper) {

        this.expenseMapper = expenseMapper;
        this.approvalRouteMapper = approvalRouteMapper;
        this.approvalHistoryMapper = approvalHistoryMapper;
    }

    public boolean canView(Integer expenseId, LoginUser loginUser) {
        if (expenseId == null || loginUser == null) {
            return false;
        }
        if (isOwner(expenseId, loginUser)) {
            return true;
        }
        if (!loginUser.isApprover()) {
            return false;
        }
        Expense expense = expenseMapper.findAccessibleByApprover(expenseId, loginUser.getUserId()).orElse(null);
        if (expense == null) {
            return false;
        }
        if (!expense.getStatus().isPending()) {
            return true;
        }
        if (expense.getApplicant() == null || expense.getApplicant().getDeptId() == null) {
            return false;
        }
        Integer deptId = expense.getApplicant().getDeptId();
        return matchesCurrentStep(deptId, expenseId, loginUser, false)
                || approvalHistoryMapper.existsApprovedByUser(
                        expenseId,
                        loginUser.getUserId()
        );
    }

    public boolean canEdit(Integer expenseId, LoginUser loginUser) {
        if (expenseId == null || loginUser == null) {
            return false;
        }
        return expenseMapper.findByIdAndUserId(expenseId, loginUser.getUserId())
                .map(expense -> expense.getStatus() != null && expense.getStatus().isEditable())
                .orElse(false);
    }

    public boolean canApprove(Integer expenseId, LoginUser loginUser) {
        if (expenseId == null || loginUser == null || !loginUser.isApprover()) {
            return false;
        }
        Expense expense = expenseMapper.findAccessibleByApprover(expenseId, loginUser.getUserId()).orElse(null);
        if (expense == null || !expense.getStatus().isPending()) {
            return false;
        }
        if (expense.getApplicant() == null || expense.getApplicant().getDeptId() == null) {
            return false;
        }
        return approvalRouteMapper.findCurrentStep(expense.getApplicant().getDeptId(), expenseId)
                .map(route -> loginUser.getUserId().equals(route.getApproverUserId()))
                .orElse(false);
    }

    public boolean isRouteMember(Integer expenseId, LoginUser loginUser) {
        if (expenseId == null || loginUser == null || !loginUser.isApprover()) {
            return false;
        }
        return expenseMapper.findAccessibleByApprover(expenseId, loginUser.getUserId()).isPresent();
    }

    public boolean isUpcomingApprover(Integer expenseId, LoginUser loginUser) {
        if (expenseId == null || loginUser == null || !loginUser.isApprover()) {
            return false;
        }
        Expense expense = expenseMapper.findAccessibleByApprover(expenseId, loginUser.getUserId()).orElse(null);
        if (expense == null || !expense.getStatus().isPending()) {
            return false;
        }
        if (expense.getApplicant() == null || expense.getApplicant().getDeptId() == null) {
            return false;
        }
        return matchesCurrentStep(expense.getApplicant().getDeptId(), expenseId, loginUser, true);
    }

    private boolean matchesCurrentStep(
            Integer deptId,
            Integer expenseId,
            LoginUser loginUser,
            boolean upcomingOnly) {
        return approvalRouteMapper.findCurrentStep(deptId, expenseId)
                .map(current -> approvalRouteMapper.findByDeptIdOrderByStep(deptId).stream()
                        .filter(route -> loginUser.getUserId().equals(route.getApproverUserId()))
                        .anyMatch(route -> route.getStepNumber() != null
                                && current.getStepNumber() != null
                                && (upcomingOnly
                                ? route.getStepNumber() > current.getStepNumber()
                                : route.getStepNumber() == current.getStepNumber())))
                .orElse(false);
    }

    public boolean isOwner(Integer expenseId, LoginUser loginUser) {
        if (expenseId == null || loginUser == null) {
            return false;
        }
        return expenseMapper.findByIdAndUserId(expenseId, loginUser.getUserId()).isPresent();
    }

    public boolean canWithdraw(Integer expenseId, LoginUser loginUser) {
        if (expenseId == null || loginUser == null) {
            return false;
        }
        return expenseMapper.findByIdAndUserId(expenseId, loginUser.getUserId())
                .map(expense -> expense.getStatus() != null && expense.getStatus().isPending())
                .orElse(false);
    }

}
