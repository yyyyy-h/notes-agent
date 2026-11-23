package com.notesagent.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * 架构约束测试。
 *
 * <p>存在的理由（M11 / 1A 依赖铁律）："模型层不得直连数据库""交付层与模型层不得反向依赖"
 * 这类约束如果只写在文档里，迟早被一次"就这一次"破掉。这里把它们变成会红的测试。
 *
 * <p>领域内核（M3 = com.notesagent.domain）现在还不存在，所以对它"依赖集合为空"的断言
 * 等切片 0 落地时再加——现在加一条针对空包的规则只是自欺。
 */
@AnalyzeClasses(packages = "com.notesagent")
class ArchitectureTest {

    @ArchTest
    static final ArchRule 模型层不得直连数据库 = noClasses()
            .that().resideInAPackage("com.notesagent.agent..")
            .should().dependOnClassesThat()
            .resideInAnyPackage("java.sql..", "javax.sql..", "org.springframework.jdbc..");

    @ArchTest
    static final ArchRule 模型层不得反向依赖交付层 = noClasses()
            .that().resideInAPackage("com.notesagent.agent..")
            .should().dependOnClassesThat()
            .resideInAnyPackage("com.notesagent.api..");

    @ArchTest
    static final ArchRule 模型层不得依赖持久化层 = noClasses()
            .that().resideInAPackage("com.notesagent.agent..")
            .should().dependOnClassesThat()
            .resideInAnyPackage("com.notesagent.persistence..", "com.notesagent.repository..");
}
