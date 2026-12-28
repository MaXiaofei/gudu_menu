package com.gudu.xsd.modules.dish.knowledge;

import javax.sql.DataSource;

/** Real local answer implementation, with no external vector or model adapter. */
public final class DayAnswerFixture {
    private DayAnswerFixture() {}
    public static RecipeAnswers create(DataSource source) {
        var db=new RecipeDatabase(source);
        var options=new RecipeOptions();
        return new RecipeAnswers(db,new RecipeCatalog(db),new RecipeAccess(db,null,null,options),options);
    }
}
