// pantry module (SPEC §4). Imports only from core/, sync/, ui/, lib/ — never another module.
export { PantryOverview } from './PantryOverview.tsx';
export { PantrySettings } from './PantrySettings.tsx';
export { EatSoon } from './EatSoon.tsx';
export { Usage } from './Usage.tsx';
export { restockFromListItem } from './Restock.ts';
export { Recipes } from './Recipes.tsx';
export { RecipeDetail } from './RecipeDetail.tsx';
export { Inbox, InboxBell } from './Inbox.tsx';
