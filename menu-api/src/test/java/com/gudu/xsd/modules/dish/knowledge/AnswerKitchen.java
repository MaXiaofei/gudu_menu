package com.gudu.xsd.modules.dish.knowledge;

/** 仅向内存业务表补齐有效成员所需的记录，不依赖服务端登录或外部模型。 */
final class AnswerKitchen {
    private final KnowledgeFixture fixture;
    private final RecipeAnswers service;

    AnswerKitchen(KnowledgeFixture fixture) {
        this.fixture = fixture;
        var sql = fixture.db.sql;
        sql.execute("create table family(id bigint primary key, status varchar(16))");
        sql.execute("create table account(id bigint primary key, status varchar(16), deleted_at timestamp)");
        sql.update("insert into family values (1,'ACTIVE'),(2,'ACTIVE')");
        sql.update("insert into account values (3,'ACTIVE',null),(5,'ACTIVE',null)");
        sql.update("insert into family_membership values(5,2)");
        fixture.options.isolated = true;
        var access = new RecipeAccess(fixture.db, fixture.budget, fixture.consentService, fixture.options);
        service = new RecipeAnswers(fixture.db, fixture.catalog, access, fixture.options);
    }

    RecipeAnswers service() {
        return service;
    }

    void member(Runnable body) {
        fixture.family(body);
    }
}
