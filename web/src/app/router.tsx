import { createBrowserRouter, Navigate, useParams } from 'react-router';
import { HomeFeed } from '../core/HomeFeed.tsx';
import { joinPath } from '../core/InviteSheet.ts';
import { HouseholdSettings } from '../core/HouseholdSettings.tsx';
import { NotificationPrefs } from '../core/NotificationPrefs.tsx';
import { Profile } from '../core/Profile.tsx';
import { RecentlyDeleted } from '../core/RecentlyDeleted.tsx';
import { Search } from '../core/Search.tsx';
import { Members } from '../core/Members.tsx';
import { Welcome } from '../core/Welcome.tsx';
import { Landing } from '../core/auth/Landing.tsx';
import { RequireAuth } from '../core/auth/RequireAuth.tsx';
import { SignIn } from '../core/auth/SignIn.tsx';
import { ListDetail, Lists, SharedList, StoreDetail, Stores } from '../shopping/index.ts';
import { EatSoon, Inbox, restockFromListItem, PantryOverview, PantrySettings, RecipeDetail, Recipes, Usage } from '../pantry/index.ts';
import { AssetDetail, Assets, Contractors, Dashboard, House, LogDetail, LogList, TaskDetail, TasksList, Templates } from '../maintenance/index.ts';
import { RequireModule } from './RequireModule.tsx';
import { Shell } from './Shell.tsx';

// An invite link opens the join card with the code filled in; joining still needs a tap.
export function JoinRedirect() {
  const { code = '' } = useParams();
  return <Navigate to={joinPath(code)} replace />;
}

export function createAppRouter() {
  return createBrowserRouter([
    { path: '/signin', element: <SignIn /> },
    { path: '/auth/callback', element: <Landing /> },
    // SHOP-13: public, outside the auth gate and the Shell; the token is the only credential.
    { path: '/shared/:token', element: <SharedList /> },
    {
      element: <RequireAuth />,
      children: [
        // Signed-out visitors are sent to /signin?next=/join/<code> by RequireAuth.
        { path: '/join/:code', element: <JoinRedirect /> },
        {
          element: <Shell />,
          children: [
            { path: '/', element: <Landing /> },
            { path: '/welcome', element: <Welcome /> },
            {
              path: '/home',
              element: <HomeFeed />,
            },
            { path: '/household', element: <HouseholdSettings /> },
            { path: '/household/members', element: <Members /> },
            {
              element: <RequireModule module="shopping" />,
              children: [
                { path: '/shopping', element: <Lists /> },
                { path: '/shopping/stores', element: <Stores /> },
                { path: '/shopping/stores/:id', element: <StoreDetail /> },
                { path: '/shopping/:listId', element: <ListDetail onRestock={restockFromListItem} /> },
              ],
            },
            {
              element: <RequireModule module="pantry" />,
              children: [
                { path: '/pantry', element: <PantryOverview /> },
                { path: '/pantry/eat-soon', element: <EatSoon /> },
                { path: '/pantry/usage', element: <Usage /> },
                { path: '/pantry/recipes', element: <Recipes /> },
                { path: '/pantry/recipes/:id', element: <RecipeDetail /> },
                { path: '/pantry/settings', element: <PantrySettings /> },
              ],
            },
            {
              element: <RequireModule module="maintenance" />,
              children: [
                { path: '/maintenance', element: <Dashboard /> },
                { path: '/maintenance/house', element: <House /> },
                { path: '/maintenance/assets', element: <Assets /> },
                { path: '/maintenance/assets/:id', element: <AssetDetail /> },
                { path: '/maintenance/tasks', element: <TasksList /> },
                { path: '/maintenance/tasks/:id', element: <TaskDetail /> },
                { path: '/maintenance/contractors', element: <Contractors /> },
                { path: '/maintenance/templates', element: <Templates /> },
                { path: '/maintenance/log', element: <LogList /> },
                { path: '/maintenance/log/:id', element: <LogDetail /> },
              ],
            },
            // DESIGN B10: the inbox holds every notice type, so it is not behind a module gate.
            { path: '/inbox', element: <Inbox /> },
            { path: '/search', element: <Search /> },
            { path: '/deleted', element: <RecentlyDeleted /> },
            { path: '/profile', element: <Profile /> },
            { path: '/profile/notifications', element: <NotificationPrefs /> },
          ],
        },
      ],
    },
    { path: '*', element: <Navigate to="/" replace /> },
  ]);
}
