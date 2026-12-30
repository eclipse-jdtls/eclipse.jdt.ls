/*******************************************************************************
* Copyright (c) 2019 Microsoft Corporation and others.
* All rights reserved. This program and the accompanying materials
* are made available under the terms of the Eclipse Public License 2.0
* which accompanies this distribution, and is available at
* https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*
* Contributors:
*     Microsoft Corporation - initial API and implementation
*******************************************************************************/

package org.eclipse.jdt.ls.core.internal.text.correction;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaModelMarker;
import org.eclipse.jdt.core.ILocalVariable;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.AnonymousClassDeclaration;
import org.eclipse.jdt.core.dom.Assignment;
import org.eclipse.jdt.core.dom.Block;
import org.eclipse.jdt.core.dom.BodyDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.ExpressionStatement;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.NodeFinder;
import org.eclipse.jdt.core.dom.ParenthesizedExpression;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.Statement;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.VariableDeclaration;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;
import org.eclipse.jdt.core.dom.VariableDeclarationStatement;
import org.eclipse.jdt.core.manipulation.ChangeCorrectionProposalCore;
import org.eclipse.jdt.core.refactoring.CompilationUnitChange;
import org.eclipse.jdt.internal.core.manipulation.dom.ASTResolving;
import org.eclipse.jdt.internal.corext.codemanipulation.CodeGenerationSettings;
import org.eclipse.jdt.internal.corext.dom.ASTNodes;
import org.eclipse.jdt.internal.corext.dom.Bindings;
import org.eclipse.jdt.internal.corext.dom.Selection;
import org.eclipse.jdt.internal.corext.dom.SelectionAnalyzer;
import org.eclipse.jdt.internal.corext.fix.LinkedProposalModelCore;
import org.eclipse.jdt.internal.corext.refactoring.RefactoringAvailabilityTesterCore;
import org.eclipse.jdt.internal.corext.refactoring.RefactoringCoreMessages;
import org.eclipse.jdt.internal.corext.refactoring.changes.DynamicValidationRefactoringChange;
import org.eclipse.jdt.internal.corext.refactoring.code.ExtractConstantRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.code.ExtractMethodRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.code.ExtractTempRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.code.InlineConstantRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.code.InlineMethodRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.code.InlineTempRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.code.IntroduceParameterRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.code.PromoteTempToFieldRefactoring;
import org.eclipse.jdt.internal.corext.refactoring.structure.ExtractInterfaceProcessor;
import org.eclipse.jdt.internal.corext.util.JdtFlags;
import org.eclipse.jdt.internal.ui.text.correction.proposals.AssignToVariableAssistProposalCore;
import org.eclipse.jdt.internal.ui.text.correction.proposals.RefactoringCorrectionProposalCore;
import org.eclipse.jdt.ls.core.internal.ChangeUtil;
import org.eclipse.jdt.ls.core.internal.JDTUtils;
import org.eclipse.jdt.ls.core.internal.JavaCodeActionKind;
import org.eclipse.jdt.ls.core.internal.JavaLanguageServerPlugin;
import org.eclipse.jdt.ls.core.internal.Messages;
import org.eclipse.jdt.ls.core.internal.corext.refactoring.code.ExtractFieldRefactoring;
import org.eclipse.jdt.ls.core.internal.corrections.CorrectionMessages;
import org.eclipse.jdt.ls.core.internal.corrections.ProposalKindWrapper;
import org.eclipse.jdt.ls.core.internal.corrections.proposals.IProposalRelevance;
import org.eclipse.jdt.ls.core.internal.handlers.CodeActionHandler;
import org.eclipse.jdt.ls.core.internal.handlers.GetRefactorEditHandler;
import org.eclipse.jdt.ls.core.internal.preferences.PreferenceManager;
import org.eclipse.jdt.ui.text.java.IInvocationContext;
import org.eclipse.jdt.ui.text.java.IProblemLocation;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CheckConditionsOperation;
import org.eclipse.ltk.core.refactoring.CreateChangeOperation;
import org.eclipse.ltk.core.refactoring.NullChange;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.eclipse.ltk.core.refactoring.TextEditBasedChangeGroup;

public class RefactorProposalUtility {
	public static final String APPLY_REFACTORING_COMMAND_ID = "java.action.applyRefactoringCommand";
	public static final String EXTRACT_VARIABLE_ALL_OCCURRENCE_COMMAND = "extractVariableAllOccurrence";
	public static final String EXTRACT_VARIABLE_COMMAND = "extractVariable";
	public static final String ASSIGN_VARIABLE_COMMAND = "assignVariable";
	public static final String EXTRACT_CONSTANT_COMMAND = "extractConstant";
	public static final String EXTRACT_METHOD_COMMAND = "extractMethod";
	public static final String EXTRACT_FIELD_COMMAND = "extractField";
	public static final String EXTRACT_INTERFACE_COMMAND = "extractInterface";
	public static final String CHANGE_SIGNATURE_COMMAND = "changeSignature";
	public static final String ASSIGN_FIELD_COMMAND = "assignField";
	public static final String CONVERT_VARIABLE_TO_FIELD_COMMAND = "convertVariableToField";
	public static final String MOVE_FILE_COMMAND = "moveFile";
	public static final String MOVE_INSTANCE_METHOD_COMMAND = "moveInstanceMethod";
	public static final String MOVE_STATIC_MEMBER_COMMAND = "moveStaticMember";
	public static final String MOVE_TYPE_COMMAND = "moveType";
	public static final String INLINE_METHOD_COMMAND = "inlineMethod";
	public static final String INLINE_CONSTANT_COMMAND = "inlineConstant";
	public static final String INLINE_LOCAL_VARIABLE_COMMAND = "inlineLocalVariable";
	public static final String INTRODUCE_PARAMETER_COMMAND = "introduceParameter";

	public static List<ProposalKindWrapper> getMoveRefactoringProposals(CodeActionParams params, IInvocationContext context) {
		int relevance = IProposalRelevance.MOVE_REFACTORING;
		List<String> kindOfActions = params.getContext().getOnly();
		boolean alwaysShowMove = kindOfActions != null && kindOfActions.contains(CodeActionKind.Refactor);
		ASTNode node = context.getCoveredNode();
		if (node == null) {
			node = context.getCoveringNode();
		}
		node = getDeclarationNode(node, alwaysShowMove);

		ICompilationUnit cu = context.getCompilationUnit();
		String uri = JDTUtils.toURI(cu);
		if (cu != null && node != null) {
			try {
				if (node instanceof MethodDeclaration || node instanceof FieldDeclaration || node instanceof AbstractTypeDeclaration) {
					String displayName = getDisplayName(node);
					String label = alwaysShowMove ? ActionMessages.MoveRefactoringAction_label : Messages.format(ActionMessages.MoveRefactoringAction_templateLabel, displayName);
					int memberType = node.getNodeType();
					String enclosingTypeName = getEnclosingType(node);
					String projectName = cu.getJavaProject().getProject().getName();
					if (node instanceof AbstractTypeDeclaration typeDecl) {
						MoveTypeInfo moveTypeInfo = new MoveTypeInfo(displayName, enclosingTypeName, projectName);
						if (isMoveInnerAvailable(typeDecl)) {
							moveTypeInfo.addDestinationKind("newFile");
						}

						if (isMoveStaticMemberAvailable(node)) {
							moveTypeInfo.addDestinationKind("class");
						}

						// move inner type.
						if (moveTypeInfo.isMoveAvaiable()) {
							CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID,
									Arrays.asList(MOVE_TYPE_COMMAND, params, moveTypeInfo));
							return Collections.singletonList(CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_MOVE));
						}

						// move ICompilationUnit.
						CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, RefactorProposalUtility.APPLY_REFACTORING_COMMAND_ID,
								Arrays.asList(MOVE_FILE_COMMAND, params, new MoveFileInfo(uri)));
						return Collections.singletonList(CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_MOVE));
					} else if (JdtFlags.isStatic((BodyDeclaration) node)) {
						// move static member.
						if (isMoveStaticMemberAvailable(node)) {
							CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID,
									Arrays.asList(MOVE_STATIC_MEMBER_COMMAND, params, new MoveMemberInfo(displayName, memberType, enclosingTypeName, projectName)));
							return Collections.singletonList(CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_MOVE));
						}
					} else if (node instanceof MethodDeclaration methodDecl) {
						// move instance method.
						if (isMoveMethodAvailable(methodDecl)) {
							CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(MOVE_INSTANCE_METHOD_COMMAND, params, new MoveMemberInfo(displayName)));
							return Collections.singletonList(CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_MOVE));
						}
					}
				}
			} catch (JavaModelException e) {
				// do nothing.
			}
			return Collections.emptyList();
		}
		if( alwaysShowMove ) {
			CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(ActionMessages.MoveRefactoringAction_label, cu, relevance, RefactorProposalUtility.APPLY_REFACTORING_COMMAND_ID,
					Arrays.asList(MOVE_FILE_COMMAND, params, new MoveFileInfo(uri)));
			return Collections.singletonList(CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_MOVE));
		}

		return Collections.emptyList();

	}

	private static ASTNode getDeclarationNode(ASTNode node, boolean alwaysShowMove) {
		if (node == null) {
			return null;
		}

		if (alwaysShowMove) {
			while (node != null && !(node instanceof BodyDeclaration)) {
				node = node.getParent();
			}
		} else {
			/**
			 * When selection is within a Block but not within other ASTNode (where we don't
			 * want to provide this refactoring), its covering node is the whole
			 * BodyDeclaration. See
			 * https://github.com/redhat-developer/vscode-java/issues/1074#issuecomment-672520911
			 */
			if (node instanceof BodyDeclaration) {
				return null;
			}
			while (node != null && !(node instanceof BodyDeclaration) && !(node instanceof Statement)) {
				node = node.getParent();
			}
		}
		return node;
	}

	private static boolean isMoveMethodAvailable(MethodDeclaration declaration) throws JavaModelException {
		IMethodBinding methodBinding = declaration.resolveBinding();
		IMethod method = methodBinding == null ? null : (IMethod) methodBinding.getJavaElement();
		return method != null && RefactoringAvailabilityTesterCore.isMoveMethodAvailable(method);
	}

	private static boolean isMoveStaticMemberAvailable(ASTNode declaration) throws JavaModelException {
		if (declaration instanceof MethodDeclaration methodDecl) {
			IMethodBinding method = methodDecl.resolveBinding();
			return method != null && RefactoringAvailabilityTesterCore.isMoveStaticAvailable((IMember) method.getJavaElement());
		} else if (declaration instanceof FieldDeclaration fieldDecl) {
			List<IMember> members = new ArrayList<>();
			for (Object fragment : fieldDecl.fragments()) {
				IVariableBinding variable = ((VariableDeclarationFragment) fragment).resolveBinding();
				if (variable != null) {
					members.add((IField) variable.getJavaElement());
				}
			}
			return RefactoringAvailabilityTesterCore.isMoveStaticMembersAvailable(members.toArray(new IMember[0]));
		} else if (declaration instanceof AbstractTypeDeclaration typeDecl) {
			ITypeBinding type = typeDecl.resolveBinding();
			return type != null && RefactoringAvailabilityTesterCore.isMoveStaticAvailable((IType) type.getJavaElement());
		}

		return false;
	}

	private static boolean isMoveInnerAvailable(AbstractTypeDeclaration declaration) throws JavaModelException {
		ITypeBinding type = declaration.resolveBinding();
		if (type != null) {
			return RefactoringAvailabilityTesterCore.isMoveInnerAvailable((IType) type.getJavaElement());
		}

		return false;
	}

	private static String getDisplayName(ASTNode declaration) {
		if (declaration instanceof MethodDeclaration methodDecl) {
			IMethodBinding method = methodDecl.resolveBinding();
			if (method != null) {
				String name = method.getName();
				String[] parameters = Stream.of(method.getParameterTypes()).map(type -> type.getName()).toArray(String[]::new);
				return name + "(" + String.join(",", parameters) + ")";
			}
		} else if (declaration instanceof FieldDeclaration fieldDecl) {
			List<String> fieldNames = new ArrayList<>();
			for (Object fragment : fieldDecl.fragments()) {
				IVariableBinding variable = ((VariableDeclarationFragment) fragment).resolveBinding();
				if (variable != null) {
					fieldNames.add(variable.getName());
				}
			}
			return String.join(",", fieldNames);
		} else if (declaration instanceof AbstractTypeDeclaration typeDecl) {
			ITypeBinding type = typeDecl.resolveBinding();
			if (type != null) {
				return type.getName();
			}
		}

		return null;
	}

	private static String getEnclosingType(ASTNode declaration) {
		ASTNode node = declaration == null ? null : declaration.getParent();
		ITypeBinding type = ASTNodes.getEnclosingType(node);
		return type == null ? null : type.getQualifiedName();
	}

	public static ProposalKindWrapper getInlineProposal(CodeActionParams params, IInvocationContext context, ASTNode node, boolean returnAsCommand) {
		if (!(node instanceof SimpleName name)) {
			return null;
		}

		IBinding binding = name.resolveBinding();
		try {
			String command;
			String label;
			IMethod selectedMethod = null;
			if (binding instanceof IVariableBinding varBinding) {
				if (varBinding.isParameter()) {
					return null;
				}
				if (varBinding.isField()) {
					// Inline Constant (static final field)
					if (!RefactoringAvailabilityTesterCore.isInlineConstantAvailable((IField) varBinding.getJavaElement())) {
						return null;
					}
					command = INLINE_CONSTANT_COMMAND;
					label = ActionMessages.InlineConstantRefactoringAction_label;
				} else {
					// Inline Local Variable
					// https://github.com/eclipse-jdtls/eclipse.jdt.ls/issues/3321
					// I haven't enhanced it because InlineVariableTest.testInlineLocalVariableWithNoReferences() fails; can be enhanced
					ASTNode declaration = context.getASTRoot().findDeclaringNode(varBinding);
					if (!(declaration instanceof VariableDeclarationFragment) || declaration.getLocationInParent() != VariableDeclarationStatement.FRAGMENTS_PROPERTY
							|| !(binding.getJavaElement() instanceof ILocalVariable localVar) || !RefactoringAvailabilityTesterCore.isInlineTempAvailable(localVar)) {
						return null;
					}
					command = INLINE_LOCAL_VARIABLE_COMMAND;
					label = CorrectionMessages.QuickAssistProcessor_inline_local_description;
				}
			} else if (binding instanceof IMethodBinding) {
				boolean isUnnamedClass = List.of(context.getCompilationUnit().getTypes()).stream().anyMatch(JDTUtils::isUnnamedClass);
				// Inline Method
				selectedMethod = (IMethod) binding.getJavaElement();
				if (isUnnamedClass || !RefactoringAvailabilityTesterCore.isInlineMethodAvailable(selectedMethod)) {
					return null;
				}
				command = INLINE_METHOD_COMMAND;
				label = ActionMessages.InlineMethodRefactoringAction_label;
			} else {
				return null;
			}
			Refactoring refactoring = switch (command) {
				case INLINE_CONSTANT_COMMAND -> new InlineConstantRefactoring(context.getCompilationUnit(), context.getASTRoot(), context.getSelectionOffset(), context.getSelectionLength());
				case INLINE_LOCAL_VARIABLE_COMMAND -> new InlineTempRefactoring((VariableDeclaration) context.getASTRoot().findDeclaringNode(binding));
				default -> InlineMethodRefactoring.create(context.getCompilationUnit(), context.getASTRoot(), context.getSelectionOffset(), context.getSelectionLength());
			};
			if (refactoring == null) {
				return null;
			}
			// A private method's references are only ever searched within its own compilation
			// unit (see RefactoringScopeFactory), so computing the change here just to pick the
			// right label costs nothing beyond what building the proposal's edit already requires.
			// This probe result is used only for the label: it must never be reused as the actual
			// edit below, since the edit can be resolved arbitrarily later (codeAction/resolve),
			// by which point the source - and thus the real call-site count - may have changed.
			// Only probe when the declaration itself is selected (Mode.INLINE_ALL): selecting an
			// invocation instead (Mode.INLINE_SINGLE) inlines just that one call site and leaves
			// the declaration in place by design (fDeleteSource defaults to false there), so a
			// normal, legitimate single-site inline would otherwise be misread as "no call sites".
			// Probes on a separate instance, never `refactoring` itself: checkFinalConditions() can
			// irreversibly clear InlineMethodRefactoring's fDeleteSource, so reusing the instance
			// could silently leave a used method's declaration undeleted in the real edit.
			Change change = null;
			boolean changeComputed = false;
			if (refactoring instanceof InlineMethodRefactoring inlineMethod && selectedMethod != null && JdtFlags.isPrivate(selectedMethod)
					&& inlineMethod.getInitialMode() == InlineMethodRefactoring.Mode.INLINE_ALL) {
				change = computeChange(InlineMethodRefactoring.create(context.getCompilationUnit(), context.getASTRoot(), context.getSelectionOffset(), context.getSelectionLength()));
				changeComputed = true;
				if (hasNoCallSites(change)) {
					label = ActionMessages.DeleteUnusedMethodRefactoringAction_label;
				}
			}
			ChangeCorrectionProposalCore proposal;
			if (refactoring instanceof InlineTempRefactoring inlineVariable) {
				try {
					if (!inlineVariable.checkAllConditions(new NullProgressMonitor()).isOK() || inlineVariable.getReferences().length == 0) {
						return null;
					}
				} catch (Exception e) {
					return null;
				}
				proposal = new RefactoringCorrectionProposalCore(label, context.getCompilationUnit(), refactoring, IProposalRelevance.INLINE_LOCAL);
			} else {
				proposal = new ChangeCorrectionProposalCore(label, null /*create.getChange()*/, IProposalRelevance.INLINE_LOCAL) {
					@Override
					public Change getChange() throws CoreException {
						if (refactoring.checkInitialConditions(new NullProgressMonitor()).isOK()) {
							if (refactoring instanceof InlineConstantRefactoring inlineConstant) {
								if (inlineConstant.getReferences(new NullProgressMonitor(), new RefactoringStatus()).length == 0) {
									return new NullChange();
								}
								inlineConstant.setRemoveDeclaration(inlineConstant.isDeclarationSelected());
								inlineConstant.setReplaceAllReferences(inlineConstant.isDeclarationSelected());
							}
							CheckConditionsOperation check = new CheckConditionsOperation(refactoring, CheckConditionsOperation.FINAL_CONDITIONS);
							CreateChangeOperation create = new CreateChangeOperation(check, RefactoringStatus.FATAL);
							try {
								create.run(new NullProgressMonitor());
								return create.getChange();
							} catch (CoreException e) {
								JavaLanguageServerPlugin.log(e);
							}
						}
						return new NullChange();
					}
				};
			}
			if (!returnAsCommand) {
				return CodeActionHandler.wrap(proposal, CodeActionKind.RefactorInline);
			}
			// A command must not expose an action that the original edit-based proposal would filter out.
			if (!changeComputed) {
				change = proposal.getChange();
			}
			if (!ChangeUtil.hasChanges(ChangeUtil.convertToWorkspaceEdit(change))) {
				return null;
			}
			RefactoringCorrectionCommandProposal commandProposal = new RefactoringCorrectionCommandProposal(label, context.getCompilationUnit(), IProposalRelevance.INLINE_LOCAL,
					APPLY_REFACTORING_COMMAND_ID, Arrays.asList(command, params));
			return CodeActionHandler.wrap(commandProposal, CodeActionKind.RefactorInline);
		} catch (CoreException e) {
			JavaLanguageServerPlugin.logException(e);
		}
		return null;
	}

	private static Change computeChange(Refactoring refactoring) {
		try {
			if (!refactoring.checkInitialConditions(new NullProgressMonitor()).isOK()) {
				return null;
			}
			CheckConditionsOperation check = new CheckConditionsOperation(refactoring, CheckConditionsOperation.FINAL_CONDITIONS);
			CreateChangeOperation create = new CreateChangeOperation(check, RefactoringStatus.FATAL);
			create.run(new NullProgressMonitor());
			return create.getChange();
		} catch (CoreException e) {
			JavaLanguageServerPlugin.logException(e);
			return null;
		}
	}

	/**
	 * Tells whether an inline method's computed change amounts to nothing more than removing the
	 * declaration itself, i.e. no call site was found to inline into.
	 */
	private static boolean hasNoCallSites(Change change) {
		if (!(change instanceof DynamicValidationRefactoringChange dynamicChange)) {
			return false;
		}
		List<TextEditBasedChangeGroup> changeGroups = new ArrayList<>();
		for (Change child : dynamicChange.getChildren()) {
			if (child instanceof CompilationUnitChange cuChange) {
				changeGroups.addAll(Arrays.asList(cuChange.getChangeGroups()));
			}
		}
		// A deleted declaration with no call sites produces exactly one change group: the
		// declaration's own removal, named InlineMethodRefactoring_edit_delete. Any other single
		// group (e.g. a single call site's inline edit) must not be mistaken for "no call sites".
		return changeGroups.size() == 1 && RefactoringCoreMessages.InlineMethodRefactoring_edit_delete.equals(changeGroups.get(0).getName());
	}

	public static List<ProposalKindWrapper> getExtractVariableProposals(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, boolean inferSelectionSupport) throws CoreException {
		return getExtractVariableProposals(params, context, problemsAtLocation, false, inferSelectionSupport);
	}

	public static List<ProposalKindWrapper> getExtractVariableCommandProposals(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, boolean inferSelectionSupport) throws CoreException {
		return getExtractVariableProposals(params, context, problemsAtLocation, true, inferSelectionSupport);
	}

	public static ProposalKindWrapper getExtractMethodProposal(CodeActionParams params, IInvocationContext context, ASTNode coveringNode, boolean problemsAtLocation, boolean inferSelectionSupport) throws CoreException {
		return getExtractMethodProposal(params, context, coveringNode, problemsAtLocation, null, false, inferSelectionSupport);
	}

	public static ProposalKindWrapper getExtractMethodCommandProposal(CodeActionParams params, IInvocationContext context, ASTNode coveringNode, boolean problemsAtLocation, boolean inferSelectionSupport) throws CoreException {
		return getExtractMethodProposal(params, context, coveringNode, problemsAtLocation, null, true, inferSelectionSupport);
	}

	private static List<ProposalKindWrapper> getExtractVariableProposals(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, boolean returnAsCommand, boolean inferSelectionSupport) throws CoreException {
		if (!supportsExtractVariable(context)) {
			return null;
		}

		List<ProposalKindWrapper> proposals = new ArrayList<>();
		ProposalKindWrapper proposal = getExtractVariableAllOccurrenceProposal(params, context, problemsAtLocation, null, returnAsCommand, inferSelectionSupport);
		if (proposal != null) {
			proposals.add(proposal);
		}

		proposal = getExtractVariableProposal(params, context, problemsAtLocation, null, returnAsCommand, inferSelectionSupport);
		if (proposal != null) {
			proposals.add(proposal);
		}

		proposal = getExtractConstantProposal(params, context, problemsAtLocation, null, returnAsCommand, inferSelectionSupport);
		if (proposal != null) {
			proposals.add(proposal);
		}

		return proposals;
	}

	private static boolean supportsExtractVariable(IInvocationContext context) {
		ASTNode node = context.getCoveredNode();
		if (!(node instanceof Expression)) {
			if (context.getSelectionLength() != 0) {
				return false;
			}

			node = context.getCoveringNode();
			if (!(node instanceof Expression)) {
				return false;
			}
		}

		final Expression expression = (Expression) node;
		ITypeBinding binding = expression.resolveTypeBinding();
		if (binding == null || Bindings.isVoidType(binding)) {
			return false;
		}

		try {
			boolean isUnnamedClass = List.of(context.getCompilationUnit().getTypes()).stream().anyMatch(t -> JDTUtils.isUnnamedClass(t));
			if (isUnnamedClass) {
				return false;
			}
		} catch (JavaModelException e) {
			// continue
		}

		return true;
	}

	public static ProposalKindWrapper getExtractVariableAllOccurrenceProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, boolean returnAsCommand) throws CoreException {
		return getExtractVariableAllOccurrenceProposal(params, context, problemsAtLocation, formatterOptions, returnAsCommand, false);
	}

	private static ProposalKindWrapper getExtractVariableAllOccurrenceProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, boolean returnAsCommand,
			boolean inferSelectionSupport) throws CoreException {
		final ICompilationUnit cu = context.getCompilationUnit();
		String label = CorrectionMessages.QuickAssistProcessor_extract_to_local_all_description;
		int relevance;
		if (context.getSelectionLength() == 0) {
			relevance = IProposalRelevance.EXTRACT_LOCAL_ALL_ZERO_SELECTION;
		} else if (problemsAtLocation) {
			relevance = IProposalRelevance.EXTRACT_LOCAL_ALL_ERROR;
		} else {
			relevance = IProposalRelevance.EXTRACT_LOCAL_ALL;
		}
		String declsToFinal = JavaLanguageServerPlugin.getPreferencesManager().getPreferences().getCodeGenerationAddFinalForNewDeclaration();
		boolean setFinal = "all".equals(declsToFinal) || "variables".equals(declsToFinal);
		if (inferSelectionSupport && context.getSelectionLength() == 0) {
			ASTNode parent = context.getCoveringNode();
			while (parent != null && parent instanceof Expression) {
				if (parent instanceof ParenthesizedExpression) {
					parent = parent.getParent();
					continue;
				}
				ExtractTempRefactoring refactoring = new ExtractTempRefactoring(context.getASTRoot(), parent.getStartPosition(), parent.getLength());
				refactoring.setDeclareFinal(setFinal);
				if (refactoring.checkInitialConditions(new NullProgressMonitor()).isOK()) {
					CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(EXTRACT_VARIABLE_ALL_OCCURRENCE_COMMAND, params));
					return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_VARIABLE);
				}
				parent = parent.getParent();
			}
			return null;
		}
		ExtractTempRefactoring extractTempRefactoring = new ExtractTempRefactoring(context.getASTRoot(), context.getSelectionOffset(), context.getSelectionLength(), formatterOptions);
		extractTempRefactoring.setDeclareFinal(setFinal);
		if (extractTempRefactoring.checkInitialConditions(new NullProgressMonitor()).isOK()) {
			if (returnAsCommand) {
				CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(EXTRACT_VARIABLE_ALL_OCCURRENCE_COMMAND, params));
				return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_VARIABLE);
			}

			extractTempRefactoring.setReplaceAllOccurrences(true);
			LinkedProposalModelCore linkedProposalModel = new LinkedProposalModelCore();
			extractTempRefactoring.setLinkedProposalModel(linkedProposalModel);
			extractTempRefactoring.setCheckResultForCompileProblems(false);
			RefactoringCorrectionProposalCore proposal = new RefactoringCorrectionProposalCore(label, cu, extractTempRefactoring, relevance) {
				@Override
				protected void init(Refactoring refactoring) throws CoreException {
					ExtractTempRefactoring etr = (ExtractTempRefactoring) refactoring;
					etr.setTempName(etr.guessTempName()); // expensive
				}
			};
			proposal.setLinkedProposalModel(linkedProposalModel);
			return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_VARIABLE);
		}

		return null;
	}

	public static ProposalKindWrapper getExtractVariableProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, boolean returnAsCommand) throws CoreException {
		return getExtractVariableProposal(params, context, problemsAtLocation, formatterOptions, returnAsCommand, false);
	}

	private static ProposalKindWrapper getExtractVariableProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, boolean returnAsCommand, boolean inferSelectionSupport)
			throws CoreException {
		final ICompilationUnit cu = context.getCompilationUnit();
		String label = CorrectionMessages.QuickAssistProcessor_extract_to_local_description;
		int relevance;
		if (context.getSelectionLength() == 0) {
			relevance = IProposalRelevance.EXTRACT_LOCAL_ZERO_SELECTION;
		} else if (problemsAtLocation) {
			relevance = IProposalRelevance.EXTRACT_LOCAL_ERROR;
		} else {
			relevance = IProposalRelevance.EXTRACT_LOCAL;
		}
		String declsToFinal = JavaLanguageServerPlugin.getPreferencesManager().getPreferences().getCodeGenerationAddFinalForNewDeclaration();
		boolean setFinal = "all".equals(declsToFinal) || "variables".equals(declsToFinal);
		if (inferSelectionSupport && context.getSelectionLength() == 0) {
			ASTNode parent = context.getCoveringNode();
			while (parent != null && parent instanceof Expression) {
				if (parent instanceof ParenthesizedExpression) {
					parent = parent.getParent();
					continue;
				}
				ExtractTempRefactoring refactoring = new ExtractTempRefactoring(context.getASTRoot(), parent.getStartPosition(), parent.getLength());
				refactoring.setDeclareFinal(setFinal);
				if (refactoring.checkInitialConditions(new NullProgressMonitor()).isOK()) {
					CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(EXTRACT_VARIABLE_COMMAND, params));
					return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_VARIABLE);
				}
				parent = parent.getParent();
			}
			return null;
		}
		ExtractTempRefactoring extractTempRefactoringSelectedOnly = new ExtractTempRefactoring(context.getASTRoot(), context.getSelectionOffset(), context.getSelectionLength(), formatterOptions);
		extractTempRefactoringSelectedOnly.setReplaceAllOccurrences(false);
		extractTempRefactoringSelectedOnly.setDeclareFinal(setFinal);
		if (extractTempRefactoringSelectedOnly.checkInitialConditions(new NullProgressMonitor()).isOK()) {
			if (returnAsCommand) {
				CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(EXTRACT_VARIABLE_COMMAND, params));
				return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_VARIABLE);
			}

			LinkedProposalModelCore linkedProposalModel = new LinkedProposalModelCore();
			extractTempRefactoringSelectedOnly.setLinkedProposalModel(linkedProposalModel);
			extractTempRefactoringSelectedOnly.setCheckResultForCompileProblems(false);
			RefactoringCorrectionProposalCore proposal = new RefactoringCorrectionProposalCore(label, cu, extractTempRefactoringSelectedOnly, relevance) {
				@Override
				protected void init(Refactoring refactoring) throws CoreException {
					ExtractTempRefactoring etr = (ExtractTempRefactoring) refactoring;
					etr.setTempName(etr.guessTempName()); // expensive
				}
			};
			proposal.setLinkedProposalModel(linkedProposalModel);
			return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_VARIABLE);
		}

		return null;
	}

	public static boolean containsMatchingProblem(IProblemLocation[] locations, int problemId) {
		if (locations != null) {
			for (IProblemLocation location : locations) {
				if (IJavaModelMarker.JAVA_MODEL_PROBLEM_MARKER.equals(location.getMarkerType()) && location.getProblemId() == problemId) {
					return true;
				}
			}
		}
		return false;
	}

	public static ProposalKindWrapper getAssignVariableProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, boolean returnAsCommand,
			IProblemLocation[] locations, boolean addFinal)
			throws CoreException {
		ASTNode node = context.getCoveringNode();
		Statement statement = ASTResolving.findParentStatement(node);
		if (!(statement instanceof ExpressionStatement)) {
			return null;
		}
		ExpressionStatement expressionStatement = (ExpressionStatement) statement;
		Expression expression = expressionStatement.getExpression();
		if (expression.getNodeType() == ASTNode.ASSIGNMENT) {
			return null;
		}
		ITypeBinding typeBinding = expression.resolveTypeBinding();
		typeBinding = Bindings.normalizeTypeBinding(typeBinding);
		if (typeBinding == null) {
			return null;
		}
		if (containsMatchingProblem(locations, IProblem.UnusedObjectAllocation)) {
			return null;
		}
		final ICompilationUnit cu = context.getCompilationUnit();
		int relevance;
		if (context.getSelectionLength() == 0) {
			relevance = IProposalRelevance.EXTRACT_LOCAL_ZERO_SELECTION;
		} else if (problemsAtLocation) {
			relevance = IProposalRelevance.EXTRACT_LOCAL_ERROR;
		} else {
			relevance = IProposalRelevance.EXTRACT_LOCAL;
		}
		if (returnAsCommand) {
			AssignToVariableAssistCommandProposal p = new AssignToVariableAssistCommandProposal(cu, AssignToVariableAssistProposalCore.LOCAL, expressionStatement, typeBinding, relevance,
					APPLY_REFACTORING_COMMAND_ID,
					Arrays.asList(ASSIGN_VARIABLE_COMMAND, params), addFinal);
			return CodeActionHandler.wrap(p, JavaCodeActionKind.REFACTOR_ASSIGN_VARIABLE);
		} else {
			AssignToVariableAssistProposalCore p = new AssignToVariableAssistProposalCore(cu, AssignToVariableAssistProposalCore.LOCAL, expressionStatement, typeBinding, relevance, addFinal);
			return CodeActionHandler.wrap(p, JavaCodeActionKind.REFACTOR_ASSIGN_VARIABLE);
		}
	}

	public static ProposalKindWrapper getAssignFieldProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, boolean returnAsCommand,
			IProblemLocation[] locations) throws CoreException {
		String declsToFinal = JavaLanguageServerPlugin.getPreferencesManager().getPreferences().getCodeGenerationAddFinalForNewDeclaration();
		ASTNode node = context.getCoveringNode();
		Statement statement = ASTResolving.findParentStatement(node);
		if (!(statement instanceof ExpressionStatement)) {
			return null;
		}
		ExpressionStatement expressionStatement = (ExpressionStatement) statement;
		Expression expression = expressionStatement.getExpression();
		if (expression.getNodeType() == ASTNode.ASSIGNMENT) {
			return null;
		}
		ITypeBinding typeBinding = expression.resolveTypeBinding();
		typeBinding = Bindings.normalizeTypeBinding(typeBinding);
		if (typeBinding == null) {
			return null;
		}
		if (containsMatchingProblem(locations, IProblem.UnusedObjectAllocation)) {
			return null;
		}
		final ICompilationUnit cu = context.getCompilationUnit();
		ASTNode type = ASTResolving.findParentType(expression);
		if (type != null) {
			int relevance;
			if (context.getSelectionLength() == 0) {
				relevance = IProposalRelevance.EXTRACT_LOCAL_ZERO_SELECTION;
			} else if (problemsAtLocation) {
				relevance = IProposalRelevance.EXTRACT_LOCAL_ERROR;
			} else {
				relevance = IProposalRelevance.EXTRACT_LOCAL;
			}

			if (returnAsCommand) {
				AssignToVariableAssistCommandProposal proposal = new AssignToVariableAssistCommandProposal(cu, AssignToVariableAssistProposalCore.FIELD, expressionStatement, typeBinding, relevance, APPLY_REFACTORING_COMMAND_ID,
						Arrays.asList(ASSIGN_FIELD_COMMAND, params), ("all".equals(declsToFinal) || "fields".equals(declsToFinal)));
				return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_ASSIGN_FIELD);
			} else {
				AssignToVariableAssistProposalCore proposal = new AssignToVariableAssistProposalCore(cu, AssignToVariableAssistProposalCore.FIELD, expressionStatement, typeBinding, relevance,
						("all".equals(declsToFinal) || "fields".equals(declsToFinal)));
				return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_ASSIGN_FIELD);
			}
		}
		return null;
	}

	/**
	 * Merge the "Extract to Field" and "Convert Local Variable to Field" to a
	 * generic "Extract to Field".
	 */
	public static ProposalKindWrapper getGenericExtractFieldProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, String initializeIn, boolean returnAsCommand,
			boolean inferSelectionSupport)
			throws CoreException {
		ProposalKindWrapper proposal = getConvertVariableToFieldProposal(params, context, problemsAtLocation, formatterOptions, initializeIn, returnAsCommand);
		if (proposal != null) {
			return proposal;
		}

		return getExtractFieldProposal(params, context, problemsAtLocation, formatterOptions, initializeIn, returnAsCommand, inferSelectionSupport);
	}

	public static ProposalKindWrapper getExtractFieldProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, String initializeIn, boolean returnAsCommand)
			throws CoreException {
		return getExtractFieldProposal(params, context, problemsAtLocation, formatterOptions, initializeIn, returnAsCommand, false);
	}

	private static ProposalKindWrapper getExtractFieldProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, String initializeIn, boolean returnAsCommand,
			boolean inferSelectionSupport) throws CoreException {
		if (!supportsExtractVariable(context)) {
			return null;
		}
		final ICompilationUnit cu = context.getCompilationUnit();
		String label = CorrectionMessages.QuickAssistProcessor_extract_to_field_description;
		int relevance;
		if (context.getSelectionLength() == 0) {
			relevance = IProposalRelevance.EXTRACT_LOCAL_ZERO_SELECTION;
		} else if (problemsAtLocation) {
			relevance = IProposalRelevance.EXTRACT_LOCAL_ERROR;
		} else {
			relevance = IProposalRelevance.EXTRACT_LOCAL;
		}
		if (context.getSelectionLength() == 0 && inferSelectionSupport) {
			ASTNode parent = context.getCoveringNode();
			while (parent != null && parent instanceof Expression) {
				if (parent instanceof ParenthesizedExpression) {
					parent = parent.getParent();
					continue;
				}
				ExtractFieldRefactoring refactoring = new ExtractFieldRefactoring(context.getASTRoot(), parent.getStartPosition(), parent.getLength());
				if (refactoring.checkInitialConditions(new NullProgressMonitor()).isOK()) {
					InitializeScope scope = InitializeScope.fromName(initializeIn);
					if (scope != null) {
						refactoring.setInitializeIn(scope.ordinal());
					}
					List<String> scopes = getInitializeScopes(refactoring);
					if (!scopes.isEmpty()) {
						CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(EXTRACT_FIELD_COMMAND, params));
						return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_FIELD);
					}
				}
				parent = parent.getParent();
			}
			return null;
		}
		ExtractFieldRefactoring extractFieldRefactoringSelectedOnly = new ExtractFieldRefactoring(context.getASTRoot(), context.getSelectionOffset(), context.getSelectionLength());
		extractFieldRefactoringSelectedOnly.setFormatterOptions(formatterOptions);
		if (extractFieldRefactoringSelectedOnly.checkInitialConditions(new NullProgressMonitor()).isOK()) {
			InitializeScope scope = InitializeScope.fromName(initializeIn);
			if (scope != null) {
				extractFieldRefactoringSelectedOnly.setInitializeIn(scope.ordinal());
			}
			if (returnAsCommand) {
				List<String> scopes = getInitializeScopes(extractFieldRefactoringSelectedOnly);
				CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(EXTRACT_FIELD_COMMAND, params, new ExtractFieldInfo(scopes)));
				return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_FIELD);
			}
			LinkedProposalModelCore linkedProposalModel = new LinkedProposalModelCore();
			extractFieldRefactoringSelectedOnly.setLinkedProposalModel(linkedProposalModel);
			RefactoringCorrectionProposalCore proposal = new RefactoringCorrectionProposalCore(label, cu, extractFieldRefactoringSelectedOnly, relevance) {
				@Override
				protected void init(Refactoring refactoring) throws CoreException {
					ExtractFieldRefactoring etr = (ExtractFieldRefactoring) refactoring;
					etr.setFieldName(etr.guessFieldName()); // expensive
				}
			};
			proposal.setLinkedProposalModel(linkedProposalModel);
			return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_FIELD);
		}

		return null;
	}

	public static List<String> getInitializeScopes(ExtractFieldRefactoring refactoring) throws CoreException {
		List<String> scopes = new ArrayList<>();
		if (refactoring.canEnableSettingDeclareInMethod()) {
			scopes.add(InitializeScope.CURRENT_METHOD.getName());
		}

		if (refactoring.canEnableSettingDeclareInFieldDeclaration()) {
			scopes.add(InitializeScope.FIELD_DECLARATION.getName());
		}

		if (refactoring.canEnableSettingDeclareInConstructors()) {
			scopes.add(InitializeScope.CLASS_CONSTRUCTORS.getName());
		}
		return scopes;
	}

	public static ProposalKindWrapper getExtractConstantProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, boolean returnAsCommand) throws CoreException {
		return getExtractConstantProposal(params, context, problemsAtLocation, formatterOptions, returnAsCommand, false);
	}

	private static ProposalKindWrapper getExtractConstantProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, boolean returnAsCommand, boolean inferSelectionSupport)
			throws CoreException {
		final ICompilationUnit cu = context.getCompilationUnit();
		String label = CorrectionMessages.QuickAssistProcessor_extract_to_constant_description;
		int relevance;
		if (context.getSelectionLength() == 0) {
			relevance = IProposalRelevance.EXTRACT_CONSTANT_ZERO_SELECTION;
		} else if (problemsAtLocation) {
			relevance = IProposalRelevance.EXTRACT_CONSTANT_ERROR;
		} else {
			relevance = IProposalRelevance.EXTRACT_CONSTANT;
		}
		if (inferSelectionSupport && context.getSelectionLength() == 0) {
			ASTNode parent = context.getCoveringNode();
			while (parent != null && parent instanceof Expression) {
				if (parent instanceof ParenthesizedExpression) {
					parent = parent.getParent();
					continue;
				}
				ExtractConstantRefactoring refactoring = new ExtractConstantRefactoring(context.getASTRoot(), parent.getStartPosition(), parent.getLength());
				if (refactoring.checkInitialConditions(new NullProgressMonitor()).isOK() && refactoring.selectionAllStaticFinal()) {
					CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(EXTRACT_CONSTANT_COMMAND, params));
					return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_CONSTANT);
				}
				parent = parent.getParent();
			}
			return null;
		}
		ExtractConstantRefactoring extractConstRefactoring = new ExtractConstantRefactoring(context.getASTRoot(), context.getSelectionOffset(), context.getSelectionLength(), formatterOptions);
		if (extractConstRefactoring.checkInitialConditions(new NullProgressMonitor()).isOK() && extractConstRefactoring.selectionAllStaticFinal()) {
			if (returnAsCommand) {
				CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(EXTRACT_CONSTANT_COMMAND, params));
				return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_CONSTANT);
			}

			LinkedProposalModelCore linkedProposalModel = new LinkedProposalModelCore();
			extractConstRefactoring.setLinkedProposalModel(linkedProposalModel);
			extractConstRefactoring.setCheckResultForCompileProblems(false);
			RefactoringCorrectionProposalCore proposal = new RefactoringCorrectionProposalCore(label, cu, extractConstRefactoring, relevance) {
				@Override
				protected void init(Refactoring refactoring) throws CoreException {
					ExtractConstantRefactoring etr = (ExtractConstantRefactoring) refactoring;
					etr.setConstantName(etr.guessConstantName()); // expensive
				}
			};
			proposal.setLinkedProposalModel(linkedProposalModel);
			return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_CONSTANT);
		}

		return null;
	}

	public static ProposalKindWrapper getConvertVariableToFieldProposal(CodeActionParams params, IInvocationContext context, boolean problemsAtLocation, Map<String, String> formatterOptions, String initializeIn, boolean returnAsCommand)
			throws CoreException {
		ASTNode node = context.getCoveredNode();
		if (!(node instanceof SimpleName)) {
			if (context.getSelectionLength() != 0) {
				return null;
			}

			node = context.getCoveringNode();
			if (!(node instanceof SimpleName)) {
				return null;
			}
		}

		SimpleName name = (SimpleName) node;
		IBinding binding = name.resolveBinding();
		if (!(binding instanceof IVariableBinding)) {
			return null;
		}
		IVariableBinding varBinding = (IVariableBinding) binding;
		if (varBinding.isField() || varBinding.isParameter()) {
			return null;
		}
		ASTNode decl = context.getASTRoot().findDeclaringNode(varBinding);
		if (decl == null || decl.getLocationInParent() != VariableDeclarationStatement.FRAGMENTS_PROPERTY) {
			return null;
		}

		PromoteTempToFieldRefactoring refactoring = new PromoteTempToFieldRefactoring((VariableDeclaration) decl);
		refactoring.setFormatterOptions(formatterOptions);
		if (refactoring.checkInitialConditions(new NullProgressMonitor()).isOK()) {
			InitializeScope scope = InitializeScope.fromName(initializeIn);
			if (scope != null) {
				refactoring.setInitializeIn(scope.ordinal());
			}

			String label = CorrectionMessages.QuickAssistProcessor_extract_to_field_description;

			if (returnAsCommand) {
				List<String> scopes = new ArrayList<>();
				if (refactoring.canEnableSettingDeclareInMethod()) {
					scopes.add(InitializeScope.CURRENT_METHOD.getName());
				}

				if (refactoring.canEnableSettingDeclareInFieldDeclaration()) {
					scopes.add(InitializeScope.FIELD_DECLARATION.getName());
				}

				if (refactoring.canEnableSettingDeclareInConstructors()) {
					scopes.add(InitializeScope.CLASS_CONSTRUCTORS.getName());
				}
				CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, context.getCompilationUnit(), IProposalRelevance.CONVERT_LOCAL_TO_FIELD, APPLY_REFACTORING_COMMAND_ID,
						Arrays.asList(CONVERT_VARIABLE_TO_FIELD_COMMAND, params, new ExtractFieldInfo(scopes)));
				return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_FIELD);
			}

			LinkedProposalModelCore linkedProposalModel = new LinkedProposalModelCore();
			refactoring.setLinkedProposalModel(linkedProposalModel);

			RefactoringCorrectionProposalCore proposal = new RefactoringCorrectionProposalCore(label, context.getCompilationUnit(), refactoring, IProposalRelevance.CONVERT_LOCAL_TO_FIELD) {
				@Override
				protected void init(Refactoring refactoring) throws CoreException {
					PromoteTempToFieldRefactoring etr = (PromoteTempToFieldRefactoring) refactoring;
					String[] names = etr.guessFieldNames();
					if (names.length > 0) {
						etr.setFieldName(names[0]); // expensive
					}
				}
			};
			proposal.setLinkedProposalModel(linkedProposalModel);
			return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_FIELD);
		}

		return null;
	}

	public static ProposalKindWrapper getExtractMethodProposal(CodeActionParams params, IInvocationContext context, ASTNode coveringNode, boolean problemsAtLocation, Map<String, String> formattingOptions, boolean returnAsCommand)
			throws CoreException {
		return getExtractMethodProposal(params, context, coveringNode, problemsAtLocation, formattingOptions, returnAsCommand, false);
	}

	private static ProposalKindWrapper getExtractMethodProposal(CodeActionParams params, IInvocationContext context, ASTNode coveringNode, boolean problemsAtLocation, Map<String, String> formattingOptions, boolean returnAsCommand,
			boolean inferSelectionSupport) throws CoreException {
		if (!(coveringNode instanceof Expression) && !(coveringNode instanceof Statement) && !(coveringNode instanceof Block)) {
			return null;
		}
		if (coveringNode instanceof Block block) {
			@SuppressWarnings("unchecked")
			List<Statement> statements = block.statements();
			int startIndex = getIndex(context.getSelectionOffset(), statements);
			if (startIndex == -1) {
				return null;
			}
			int endIndex = getIndex(context.getSelectionOffset() + context.getSelectionLength(), statements);
			if (endIndex == -1 || endIndex <= startIndex) {
				return null;
			}
		}

		final ICompilationUnit cu = context.getCompilationUnit();
		final ExtractMethodRefactoring extractMethodRefactoring = new ExtractMethodRefactoring(context.getASTRoot(), context.getSelectionOffset(), context.getSelectionLength(), formattingOptions);
		String suggestedName = proposeMethodNameHeuristic(context, coveringNode);
		String uniqueMethodName = getUniqueMethodName(coveringNode, suggestedName);
		extractMethodRefactoring.setMethodName(uniqueMethodName);
		String label = CorrectionMessages.QuickAssistProcessor_extractmethod_description;
		int relevance = problemsAtLocation ? IProposalRelevance.EXTRACT_METHOD_ERROR : IProposalRelevance.EXTRACT_METHOD;
		if (context.getSelectionLength() == 0) {
			if (!inferSelectionSupport) {
				return null;
			}
			ASTNode parent = coveringNode;
			while (parent != null && parent instanceof Expression) {
				if (parent instanceof ParenthesizedExpression) {
					parent = parent.getParent();
					continue;
				}
				ExtractMethodRefactoring refactoring = new ExtractMethodRefactoring(context.getASTRoot(), parent.getStartPosition(), parent.getLength(), formattingOptions);
				if (refactoring.checkInitialConditions(new NullProgressMonitor()).isOK()) {
					CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(EXTRACT_METHOD_COMMAND, params));
					return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_METHOD);
				}
				parent = parent.getParent();
			}
			return null;
		} else if (extractMethodRefactoring.checkInitialConditions(new NullProgressMonitor()).isOK()) {
			if (returnAsCommand) {
				CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(EXTRACT_METHOD_COMMAND, params));
				return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_METHOD);
			}

			LinkedProposalModelCore linkedProposalModel = new LinkedProposalModelCore();
			extractMethodRefactoring.setLinkedProposalModel(linkedProposalModel);
			RefactoringCorrectionProposalCore proposal = new RefactoringCorrectionProposalCore(label, cu, extractMethodRefactoring, relevance);
			proposal.setLinkedProposalModel(linkedProposalModel);
			return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_EXTRACT_METHOD);
		}

		return null;
	}

	private static String proposeMethodNameHeuristic(IInvocationContext context, ASTNode coveringNode) {

		int selStart = context.getSelectionOffset();
		int selEnd = context.getSelectionOffset() + context.getSelectionLength();

		CompilationUnit cu = context.getASTRoot();

		// Last unused local variable
		Optional<IProblem> res = Arrays.asList(cu.getProblems()).stream().filter(p -> p.getID() == IProblem.LocalVariableIsNeverUsed).filter(p -> p.getSourceStart() >= selStart && p.getSourceEnd() <= selEnd)
				.max((p1, p2) -> p1.getSourceStart() - p2.getSourceStart());
		if (res.isPresent()) {
			IProblem problem = res.get();
			NodeFinder finder = new NodeFinder(cu, problem.getSourceStart(), problem.getSourceEnd() - problem.getSourceStart());
			ASTNode nodeVar = finder.getCoveringNode();
			if (nodeVar instanceof SimpleName) {
				return "get" + StringUtils.capitalize(((SimpleName) nodeVar).getIdentifier());
			}
		}

		// Last local variable
		SelectionAnalyzer analyzer = new SelectionAnalyzer(Selection.createFromStartLength(context.getSelectionOffset(), context.getSelectionLength()), true);
		cu.accept(analyzer);
		List<ASTNode> varDeclStatements = Arrays.asList(analyzer.getSelectedNodes()).stream().filter(e -> e.getNodeType() == ASTNode.VARIABLE_DECLARATION_STATEMENT).collect(Collectors.toList());
		// Check for entire covering node for local variable
		if (varDeclStatements.isEmpty() && coveringNode.getNodeType() == ASTNode.VARIABLE_DECLARATION_STATEMENT) {
			varDeclStatements.add(coveringNode);
		// Check for assignment statement for left hand side variable
		} else if (coveringNode.getNodeType() == ASTNode.EXPRESSION_STATEMENT && ((ExpressionStatement) coveringNode).getExpression().getNodeType() == ASTNode.ASSIGNMENT) {
			Expression leftHandSide = ((Assignment) ((ExpressionStatement) coveringNode).getExpression()).getLeftHandSide();
			if (leftHandSide.getNodeType() == ASTNode.SIMPLE_NAME) {
				return "get" + StringUtils.capitalize(((SimpleName) leftHandSide).getIdentifier());
			}
		}
		if (!varDeclStatements.isEmpty()) {
			VariableDeclarationStatement lastStatement = (VariableDeclarationStatement) varDeclStatements.get(varDeclStatements.size() - 1);
			List<?> fragments = lastStatement.fragments();
			VariableDeclarationFragment fragment = (VariableDeclarationFragment) fragments.get(0);
			String identifier = fragment.getName().getIdentifier();
			return "get" + StringUtils.capitalize(identifier);
		}

		return "extracted";
	}

	public static ProposalKindWrapper getIntroduceParameterRefactoringProposals(CodeActionParams params, IInvocationContext context, ASTNode coveringNode, boolean returnAsCommand, IProblemLocation[] problemLocations)
			throws CoreException {
		final ICompilationUnit cu = context.getCompilationUnit();
		boolean isUnnamedClass = List.of(cu.getTypes()).stream().anyMatch(t -> JDTUtils.isUnnamedClass(t));
		if (isUnnamedClass) {
			return null;
		}
		CompilationUnit root = context.getASTRoot();
		if (root == null) {
			return null;
		}
		Selection ds = Selection.createFromStartLength(context.getSelectionOffset(), context.getSelectionLength());
		SelectionAnalyzer analyzer = new SelectionAnalyzer(ds, false);
		root.accept(analyzer);
		ASTNode[] selectedNodes = analyzer.getSelectedNodes();
		coveringNode = analyzer.getLastCoveringNode();
		ASTNode node;
		// resolved in method body
		if (selectedNodes != null && selectedNodes.length > 0) {
			node = selectedNodes[0];
		} else {
			node = coveringNode;
		}
		boolean inMethodBody = false;
		if (node == null) {
			inMethodBody = true;
		} else {
			while (node != null) {
				int nodeType = node.getNodeType();
				if (nodeType == ASTNode.BLOCK && node.getParent() instanceof BodyDeclaration) {
					inMethodBody = node.getParent().getNodeType() == ASTNode.METHOD_DECLARATION;
					break;
				} else if (nodeType == ASTNode.ANONYMOUS_CLASS_DECLARATION) {
					break;
				}
				node = node.getParent();
			}
		}
		boolean inAnnotation = false;
		if (inMethodBody) {
			while (node != null) {
				if (node instanceof org.eclipse.jdt.core.dom.Annotation) {
					inAnnotation = true;
					break;
				}
				node = node.getParent();
			}
		}
		if (inMethodBody && !inAnnotation && RefactoringAvailabilityTesterCore.isIntroduceParameterAvailable(selectedNodes, coveringNode)) {
			String label = RefactoringCoreMessages.IntroduceParameterRefactoring_name + "...";
			int relevance = (problemLocations != null && problemLocations.length > 0) ? IProposalRelevance.EXTRACT_CONSTANT_ERROR : IProposalRelevance.EXTRACT_CONSTANT;
			if (returnAsCommand) {
				CUCorrectionCommandProposal proposal = new CUCorrectionCommandProposal(label, cu, relevance, APPLY_REFACTORING_COMMAND_ID, Arrays.asList(INTRODUCE_PARAMETER_COMMAND, params));
				return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_INTRODUCE_PARAMETER);
			}
			final IntroduceParameterRefactoring introduceParameterRefactoring = new IntroduceParameterRefactoring(cu, context.getSelectionOffset(), context.getSelectionLength());
			LinkedProposalModelCore linkedProposalModel = new LinkedProposalModelCore();
			introduceParameterRefactoring.setLinkedProposalModel(linkedProposalModel);
			if (introduceParameterRefactoring.checkInitialConditions(new NullProgressMonitor()).isOK()) {
				introduceParameterRefactoring.setParameterName(introduceParameterRefactoring.guessedParameterName());
				RefactoringCorrectionProposalCore proposal = new RefactoringCorrectionProposalCore(label, cu, introduceParameterRefactoring, relevance);
				proposal.setLinkedProposalModel(linkedProposalModel);
				return CodeActionHandler.wrap(proposal, JavaCodeActionKind.REFACTOR_INTRODUCE_PARAMETER);
			}
		}
		return null;
	}

	public static ProposalKindWrapper getExtractInterfaceProposal(CodeActionParams params, IInvocationContext context) {
		ICompilationUnit cu = context.getCompilationUnit();
		if (cu == null) {
			return null;
		}
		IType type = cu.findPrimaryType();
		if (type == null) {
			return null;
		}
		try {
			CodeGenerationSettings settings = PreferenceManager.getCodeGenerationSettings(cu);
			ExtractInterfaceProcessor processor = new ExtractInterfaceProcessor(type, settings);
			if (RefactoringAvailabilityTesterCore.isExtractInterfaceAvailable(type) && processor.checkInitialConditions(new NullProgressMonitor()).isOK()) {
				CUCorrectionCommandProposal p = new CUCorrectionCommandProposal(CorrectionMessages.RefactorProcessor_extract_interface, cu, IProposalRelevance.EXTRACT_INTERFACE, RefactorProposalUtility.APPLY_REFACTORING_COMMAND_ID,
						Arrays.asList(RefactorProposalUtility.EXTRACT_INTERFACE_COMMAND, params));
				return CodeActionHandler.wrap(p,  JavaCodeActionKind.REFACTOR_EXTRACT_INTERFACE);
			}
		} catch (CoreException e) {
			// Do nothing
		}
		return null;
	}

	public static ProposalKindWrapper getChangeSignatureProposal(CodeActionParams params, IInvocationContext context) {
		ICompilationUnit cu = context.getCompilationUnit();
		if (cu == null) {
			return null;
		}
		ASTNode methodNode = CodeActionUtility.inferASTNode(context.getCoveringNode(), MethodDeclaration.class);
		if (methodNode == null) {
			return null;
		}
		IMethodBinding methodBinding = ((MethodDeclaration) methodNode).resolveBinding();
		if (methodBinding == null) {
			return null;
		}
		IJavaElement element = methodBinding.getJavaElement();
		if (element instanceof IMethod method) {
			try {
				if (RefactoringAvailabilityTesterCore.isChangeSignatureAvailable(method)) {
					String label = Messages.format(org.eclipse.jdt.ls.core.internal.corext.refactoring.RefactoringCoreMessages.ChangeSignatureRefactoring_change_signature_for, new String[] { method.getElementName() });
					CUCorrectionCommandProposal p1 = new CUCorrectionCommandProposal(label, cu, IProposalRelevance.CHANGE_METHOD_SIGNATURE, RefactorProposalUtility.APPLY_REFACTORING_COMMAND_ID,
							Arrays.asList(RefactorProposalUtility.CHANGE_SIGNATURE_COMMAND, params));
					return CodeActionHandler.wrap(p1, JavaCodeActionKind.REFACTOR_CHANGE_SIGNATURE);
				}
			} catch (CoreException e) {
				JavaLanguageServerPlugin.logException(e);
			}
		}
		return null;
	}

	public static ProposalKindWrapper getRenameProposal(IInvocationContext context) {
		ICompilationUnit cu = context.getCompilationUnit();
		if (cu == null) {
			return null;
		}
		if (!(context.getCoveringNode() instanceof SimpleName name)) {
			return null;
		}
		IBinding binding = name.resolveBinding();
		IJavaElement element = binding != null ? binding.getJavaElement() : null;
		if (element == null || element.getElementType() == IJavaElement.PACKAGE_FRAGMENT) {
			return null;
		}
		try {
			if (RefactoringAvailabilityTesterCore.isRenameElementAvailable(element)) {
				GetRefactorEditHandler.RenamePosition position = new GetRefactorEditHandler.RenamePosition(JDTUtils.toURI(cu), name.getStartPosition(), name.getLength());
				CUCorrectionCommandProposal p1 = new CUCorrectionCommandProposal(CorrectionMessages.RefactorProcessor_rename, cu, IProposalRelevance.RENAME_REFACTORING, GetRefactorEditHandler.RENAME_COMMAND, Arrays.asList(position));
				return CodeActionHandler.wrap(p1, JavaCodeActionKind.REFACTOR_RENAME);
			}
		} catch (CoreException e) {
			JavaLanguageServerPlugin.logException(e);
		}
		return null;
	}

	public static String getUniqueMethodName(ASTNode astNode, String suggestedName) throws JavaModelException {
		while (astNode != null && !(astNode instanceof TypeDeclaration || astNode instanceof AnonymousClassDeclaration)) {
			astNode = astNode.getParent();
		}
		if (astNode instanceof TypeDeclaration typeDecl) {
			ITypeBinding typeBinding = typeDecl.resolveBinding();
			if (typeBinding == null) {
				return suggestedName;
			}
			IType type = (IType) typeBinding.getJavaElement();
			if (type == null) {
				return suggestedName;
			}
			IMethod[] methods = type.getMethods();

			int suggestedPostfix = 2;
			String resultName = suggestedName;
			while (suggestedPostfix < 1000) {
				if (!hasMethod(methods, resultName)) {
					return resultName;
				}
				resultName = suggestedName + suggestedPostfix++;
			}
		}
		return suggestedName;
	}

	private static boolean hasMethod(IMethod[] methods, String name) {
		for (IMethod method : methods) {
			if (name.equals(method.getElementName())) {
				return true;
			}
		}
		return false;
	}

	private static int getIndex(int offset, List<Statement> statements) {
		for (int i = 0; i < statements.size(); i++) {
			Statement s = statements.get(i);
			if (offset <= s.getStartPosition()) {
				return i;
			}
			if (offset < s.getStartPosition() + s.getLength()) {
				return -1;
			}
		}
		return statements.size();
	}

	public enum InitializeScope {
		//@formatter:off
		FIELD_DECLARATION("Field declaration"),
		CURRENT_METHOD("Current method"),
		CLASS_CONSTRUCTORS("Class constructors");
		//@formatter:on

		private final String name;

		private InitializeScope(String name) {
			this.name = name;
		}

		public String getName() {
			return name;
		}

		public static InitializeScope fromName(String name) {
			if (name != null) {
				for (InitializeScope scope : values()) {
					if (scope.name.equals(name)) {
						return scope;
					}
				}
			}

			return null;
		}
	}

	public static class ExtractFieldInfo {
		List<String> initializedScopes;

		public ExtractFieldInfo(List<String> scopes) {
			this.initializedScopes = scopes;
		}
	}

	public static class MoveFileInfo {
		public String uri;

		public MoveFileInfo(String uri) {
			this.uri = uri;
		}
	}

	public static class MoveMemberInfo {
		public String displayName;
		public int memberType;
		public String enclosingTypeName;
		public String projectName;

		public MoveMemberInfo(String displayName, int memberType, String enclosingTypeName, String projectName) {
			this.displayName = displayName;
			this.memberType = memberType;
			this.enclosingTypeName = enclosingTypeName;
			this.projectName = projectName;
		}

		public MoveMemberInfo(String displayName, String enclosingTypeName, String projectName) {
			this(displayName, 0, enclosingTypeName, projectName);
		}

		public MoveMemberInfo(String displayName) {
			this.displayName = displayName;
		}
	}

	public static class MoveTypeInfo extends MoveMemberInfo {
		public List<String> supportedDestinationKinds = new ArrayList<>();

		public MoveTypeInfo(String displayName, String enclosingTypeName, String projectName) {
			super(displayName, ASTNode.TYPE_DECLARATION, enclosingTypeName, projectName);
		}

		public void addDestinationKind(String kind) {
			supportedDestinationKinds.add(kind);
		}

		public boolean isMoveAvaiable() {
			return !supportedDestinationKinds.isEmpty();
		}
	}

}
