import { Navigate, Outlet, useLocation } from 'react-router';

import { useAuth } from '../../app/providers/AuthProvider';
import { LoadingState } from '../ui/LoadingState';

export function ProtectedRoute() {
  const { user, loading } = useAuth();
  const location = useLocation();

  if (loading) return <LoadingState label="Validando sessao..." />;
  if (!user) return <Navigate to="/login" replace state={{ from: location }} />;

  return <Outlet key={user.uid} />;
}
